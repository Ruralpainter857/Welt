//! Lossless compact encoding of the 128 x 128 cell planes of a tile.
//!
//! A plane is a row-major grid of 16384 cells of one, two or four bytes each
//! (terrain and layer bytes, heights and water levels). Encoding picks the
//! smallest of these representations:
//!
//! - uniform: a single value;
//! - palette: up to 256 distinct values and 1, 2, 4 or 8 bit indices;
//! - predicted: the residual of each cell against the median edge detector
//!   prediction (as used by LOCO-I), zig-zag coded and then either written
//!   as varints with runs of zero residuals collapsed (best for mostly flat
//!   planes) or Golomb-Rice coded with one parameter per row (best for
//!   smoothly varying heights);
//! - raw: the cells themselves, little-endian.
//!
//! Byte and short cells are treated as unsigned and int cells as signed, so
//! every bit pattern round-trips exactly.

/// Cells per side of a tile plane.
pub const SIDE: usize = 128;
/// Cells in a tile plane.
pub const CELLS: usize = SIDE * SIDE;

const UNIFORM: u8 = 0;
const PALETTE: u8 = 1;
const PREDICTED: u8 = 2;
const RAW: u8 = 3;
const PREDICTED_RICE: u8 = 4;
const VERTICAL_RICE: u8 = 5;

/// The storage width of one cell.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CellWidth {
    Byte = 1,
    Short = 2,
    Int = 4,
}

impl CellWidth {
    pub fn from_bytes(bytes: u8) -> Option<Self> {
        match bytes {
            1 => Some(Self::Byte),
            2 => Some(Self::Short),
            4 => Some(Self::Int),
            _ => None,
        }
    }

    fn bytes(self) -> usize {
        self as usize
    }

    /// The smallest and largest normalised value of this width.
    fn range(self) -> (i64, i64) {
        match self {
            Self::Byte => (0, 0xff),
            Self::Short => (0, 0xffff),
            Self::Int => (i32::MIN as i64, i32::MAX as i64),
        }
    }

    /// Normalises a value to the range of this width (unsigned for bytes and
    /// shorts), so that encoding never depends on bits above the cell width.
    fn normalise(self, value: i32) -> i32 {
        match self {
            Self::Byte => value & 0xff,
            Self::Short => value & 0xffff,
            Self::Int => value,
        }
    }
}

/// The four edges of a plane, as numbered by [`encode_edges`].
pub const EDGES: usize = 4;

/// Encodes the cells along the four edges of a plane, so that they can be read
/// without decoding the whole plane: edge 0 is the first row, 1 the last row,
/// 2 the first column and 3 the last column, each from its first cell. Each
/// cell is written as the zig-zag coded difference from the one before it (the
/// first from zero) in a varint, after normalising it as [`encode`] does.
pub fn encode_edges(width: CellWidth, cells: &[i32]) -> Vec<u8> {
    assert_eq!(cells.len(), CELLS, "a tile plane has {CELLS} cells");
    let mut out = Vec::with_capacity(EDGES * SIDE * 2);
    for edge in 0..EDGES {
        let mut previous = 0i64;
        for position in 0..SIDE {
            let value = width.normalise(cells[edge_cell(edge, position)]) as i64;
            put_varint(&mut out, zigzag(value - previous));
            previous = value;
        }
    }
    out
}

/// Decodes one edge written by [`encode_edges`] into `out`, one value per cell
/// from the first, in the same form as [`decode`] gives them.
pub fn decode_edge(
    width: CellWidth,
    data: &[u8],
    edge: usize,
    out: &mut [i32; SIDE],
) -> Result<(), MalformedPlane> {
    if edge >= EDGES {
        return Err(MalformedPlane);
    }
    let (low, high) = width.range();
    let mut at = 0;
    for current in 0..=edge {
        let mut value = 0i64;
        for position in 0..SIDE {
            let (delta, length) = varint(&data[at..]).ok_or(MalformedPlane)?;
            at += length;
            value += unzigzag(delta);
            if current == edge {
                if !(low..=high).contains(&value) {
                    return Err(MalformedPlane);
                }
                out[position] = value as i32;
            }
        }
    }
    Ok(())
}

/// The index of a cell along an edge, as numbered by [`encode_edges`].
fn edge_cell(edge: usize, position: usize) -> usize {
    match edge {
        0 => position,
        1 => position + (SIDE - 1) * SIDE,
        2 => position * SIDE,
        _ => (SIDE - 1) + position * SIDE,
    }
}

/// Reads a varint written by `put_varint`, with the number of bytes it takes.
fn varint(data: &[u8]) -> Option<(u64, usize)> {
    let mut value = 0u64;
    for (index, &byte) in data.iter().enumerate().take(10) {
        value |= u64::from(byte & 0x7f) << (7 * index);
        if byte & 0x80 == 0 {
            return Some((value, index + 1));
        }
    }
    None
}

/// Whether an encoded plane holds a single value, which decodes at once.
pub fn is_uniform(data: &[u8]) -> bool {
    data.get(1) == Some(&UNIFORM)
}

/// An encoded plane is malformed or truncated.
#[derive(Debug, PartialEq, Eq)]
pub struct MalformedPlane;

/// Encodes `cells` (exactly [`CELLS`] values, read through [`CellWidth`]
/// normalisation) into a self-describing byte vector.
pub fn encode(width: CellWidth, cells: &[i32]) -> Vec<u8> {
    assert_eq!(cells.len(), CELLS, "a tile plane has {CELLS} cells");
    let first = width.normalise(cells[0]);
    if cells.iter().all(|&cell| width.normalise(cell) == first) {
        let mut out = vec![width as u8, UNIFORM];
        put_value(&mut out, width, first);
        return out;
    }
    let raw_size = 2 + CELLS * width.bytes();
    let residuals = residuals(width, cells);
    // Work out the size of every representation first and only write the
    // smallest, preferring them in this order when sizes are equal
    // Rice coding takes the residuals of the prediction with fewer significant
    // bits in all, which is nearly always the one that codes smaller; searching
    // the row parameters of both would cost as much again as the rest
    let vertical = vertical_residuals(width, cells);
    let (rice_residuals, rice_format) =
        if significant_bits(&vertical) < significant_bits(&residuals) {
            (&vertical, VERTICAL_RICE)
        } else {
            (&residuals, PREDICTED_RICE)
        };
    let parameters = rice_parameters(rice_residuals);
    let candidates = [
        (Representation::Predicted, predicted_size(&residuals)),
        (Representation::Rice, rice_size(&parameters)),
        (
            Representation::Palette,
            palette_size(width, cells).unwrap_or(usize::MAX),
        ),
    ];
    let (best, size) = candidates
        .into_iter()
        .min_by_key(|&(_, size)| size)
        .expect("there are candidates");
    if size < raw_size {
        match best {
            Representation::Predicted => encode_predicted(width, &residuals),
            Representation::Rice => encode_rice(width, rice_format, rice_residuals, &parameters),
            Representation::Palette => encode_palette(width, cells).expect("the palette fits"),
        }
    } else {
        let mut out = Vec::with_capacity(raw_size);
        out.push(width as u8);
        out.push(RAW);
        for &cell in cells {
            put_value(&mut out, width, width.normalise(cell));
        }
        out
    }
}

#[derive(Clone, Copy)]
enum Representation {
    Predicted,
    Rice,
    Palette,
}

/// The cell width recorded in an encoded plane.
pub fn encoded_width(data: &[u8]) -> Result<CellWidth, MalformedPlane> {
    data.first()
        .copied()
        .and_then(CellWidth::from_bytes)
        .ok_or(MalformedPlane)
}

/// Decodes a plane, passing every cell index and normalised value to `put` in
/// row-major order.
pub fn decode(data: &[u8], mut put: impl FnMut(usize, i32)) -> Result<CellWidth, MalformedPlane> {
    let width = encoded_width(data)?;
    let mut reader = Reader { data, position: 2 };
    match data.get(1).copied().ok_or(MalformedPlane)? {
        UNIFORM => {
            let value = reader.value(width)?;
            for index in 0..CELLS {
                put(index, value);
            }
        }
        PALETTE => decode_palette(width, &mut reader, &mut put)?,
        PREDICTED => decode_predicted(width, &mut reader, &mut put)?,
        PREDICTED_RICE => {
            decode_rice(width, data, &mut put)?;
            return Ok(width);
        }
        VERTICAL_RICE => {
            decode_vertical_rice(width, data, &mut put)?;
            return Ok(width);
        }
        RAW => {
            for index in 0..CELLS {
                put(index, reader.value(width)?);
            }
        }
        _ => return Err(MalformedPlane),
    }
    if reader.position == data.len() {
        Ok(width)
    } else {
        Err(MalformedPlane)
    }
}

/// The size of the palette representation, or `None` if the plane has more
/// than 256 distinct values.
fn palette_size(width: CellWidth, cells: &[i32]) -> Option<usize> {
    let mut palette: Vec<i32> = Vec::new();
    let mut last = 0usize;
    for &cell in cells {
        let value = width.normalise(cell);
        if palette.get(last) != Some(&value) {
            last = match palette.iter().position(|&known| known == value) {
                Some(position) => position,
                None => {
                    if palette.len() == 256 {
                        return None;
                    }
                    palette.push(value);
                    palette.len() - 1
                }
            };
        }
    }
    let bits = index_bits(palette.len());
    Some(3 + palette.len() * width.bytes() + CELLS * bits / 8)
}

fn encode_palette(width: CellWidth, cells: &[i32]) -> Option<Vec<u8>> {
    let mut palette: Vec<i32> = Vec::new();
    let mut indices = vec![0u8; CELLS];
    // Planes rarely have more than a handful of distinct values; a linear
    // search over the most recent hit keeps this cheap without hashing.
    let mut last = 0usize;
    for (index, &cell) in cells.iter().enumerate() {
        let value = width.normalise(cell);
        if palette.get(last) != Some(&value) {
            last = match palette.iter().position(|&known| known == value) {
                Some(position) => position,
                None => {
                    if palette.len() == 256 {
                        return None;
                    }
                    palette.push(value);
                    palette.len() - 1
                }
            };
        }
        indices[index] = last as u8;
    }
    let bits = index_bits(palette.len());
    let mut out = Vec::with_capacity(3 + palette.len() * width.bytes() + CELLS * bits / 8);
    out.push(width as u8);
    out.push(PALETTE);
    out.push((palette.len() - 1) as u8);
    for &value in &palette {
        put_value(&mut out, width, value);
    }
    let per_byte = 8 / bits;
    for chunk in indices.chunks(per_byte) {
        let mut packed = 0u8;
        for (slot, &index) in chunk.iter().enumerate() {
            packed |= index << (slot * bits);
        }
        out.push(packed);
    }
    Some(out)
}

fn decode_palette(
    width: CellWidth,
    reader: &mut Reader,
    put: &mut impl FnMut(usize, i32),
) -> Result<(), MalformedPlane> {
    let count = reader.byte()? as usize + 1;
    let mut palette = Vec::with_capacity(count);
    for _ in 0..count {
        palette.push(reader.value(width)?);
    }
    let bits = index_bits(count);
    let per_byte = 8 / bits;
    let mask = ((1u16 << bits) - 1) as u8;
    let mut index = 0;
    while index < CELLS {
        let packed = reader.byte()?;
        for slot in 0..per_byte {
            let entry = ((packed >> (slot * bits)) & mask) as usize;
            put(index + slot, *palette.get(entry).ok_or(MalformedPlane)?);
        }
        index += per_byte;
    }
    Ok(())
}

fn index_bits(count: usize) -> usize {
    match count {
        0..=2 => 1,
        3..=4 => 2,
        5..=16 => 4,
        _ => 8,
    }
}

/// The median edge detector for an interior cell: the lower of the left and
/// upper neighbours where the upper-left one is at least the higher of them,
/// the higher where it is at most the lower, and the planar estimate
/// `left + up - up_left` otherwise. That is the planar estimate clamped
/// between the two neighbours, which needs no branches.
#[inline]
fn median_edge(left: i64, up: i64, up_left: i64) -> i64 {
    (left + up - up_left).clamp(left.min(up), left.max(up))
}

/// The zig-zag coded prediction residual of every cell, in row-major order.
fn residuals(width: CellWidth, cells: &[i32]) -> Vec<u64> {
    let mut residuals = vec![0u64; CELLS];
    let mut previous = [0i64; SIDE];
    let mut current = [0i64; SIDE];
    for y in 0..SIDE {
        let row = &cells[y * SIDE..(y + 1) * SIDE];
        for (x, &cell) in row.iter().enumerate() {
            current[x] = width.normalise(cell) as i64;
        }
        for x in 0..SIDE {
            // The edges of the plane are predicted from the one neighbour they have
            let predicted = match (x, y) {
                (0, 0) => 0,
                (_, 0) => current[x - 1],
                (0, _) => previous[0],
                _ => median_edge(current[x - 1], previous[x], previous[x - 1]),
            };
            residuals[x + y * SIDE] = zigzag(current[x] - predicted);
        }
        std::mem::swap(&mut previous, &mut current);
    }
    residuals
}

/// The zig-zag coded residual of every cell from its vertical prediction, in
/// row-major order: the first row is predicted from the cell to the left, the
/// second from the cell above and every other row by extending the two rows
/// above it in a straight line. Height maps, smooth at the scale of a block
/// and stored in fractions of a block, compress much better that way than
/// with the median predictor, and no cell depends on the one to its left, so
/// a row is rebuilt without a chain of dependencies.
///
/// A value and the two above it all lie within the range of an int, so a
/// residual is at most 2^33 - 2 in size and its zig-zag code fits the escape.
fn vertical_residuals(width: CellWidth, cells: &[i32]) -> Vec<u64> {
    let mut residuals = vec![0u64; CELLS];
    for y in 0..SIDE {
        for x in 0..SIDE {
            let at = x + y * SIDE;
            let value = width.normalise(cells[at]) as i64;
            let predicted = vertical_prediction(width, cells, x, y);
            residuals[at] = zigzag(value - predicted);
        }
    }
    residuals
}

/// The number of significant bits of all residuals together.
fn significant_bits(residuals: &[u64]) -> u64 {
    residuals
        .iter()
        .map(|&residual| u64::from(64 - residual.leading_zeros()))
        .sum()
}

/// The vertical prediction of the cell at `x`, `y` from the cells before it,
/// as [`vertical_residuals`] describes.
fn vertical_prediction(width: CellWidth, cells: &[i32], x: usize, y: usize) -> i64 {
    let cell = |x: usize, y: usize| width.normalise(cells[x + y * SIDE]) as i64;
    match (x, y) {
        (0, 0) => 0,
        (_, 0) => cell(x - 1, 0),
        (_, 1) => cell(x, 0),
        _ => 2 * cell(x, y - 1) - cell(x, y - 2),
    }
}

/// The size of [`encode_predicted`]'s output.
fn predicted_size(residuals: &[u64]) -> usize {
    let mut size = 2;
    let mut zeros = 0u64;
    for &residual in residuals {
        if residual == 0 {
            zeros += 1;
            continue;
        }
        if zeros > 0 {
            size += 1 + varint_size(zeros - 1);
            zeros = 0;
        }
        size += varint_size(residual);
    }
    if zeros > 0 {
        size += 1 + varint_size(zeros - 1);
    }
    size
}

fn varint_size(value: u64) -> usize {
    // The number of seven bit groups for each number of significant bits
    const GROUPS: [u8; 65] = {
        let mut groups = [0u8; 65];
        let mut bits = 0;
        while bits <= 64 {
            groups[bits] = bits.div_ceil(7) as u8;
            bits += 1;
        }
        groups
    };
    GROUPS[64 - (value | 1).leading_zeros() as usize] as usize
}

fn encode_predicted(width: CellWidth, residuals: &[u64]) -> Vec<u8> {
    let mut out = Vec::with_capacity(CELLS);
    out.push(width as u8);
    out.push(PREDICTED);
    let mut zeros = 0u64;
    for &residual in residuals {
        if residual == 0 {
            zeros += 1;
            continue;
        }
        flush_zeros(&mut out, &mut zeros);
        put_varint(&mut out, residual);
    }
    flush_zeros(&mut out, &mut zeros);
    out
}

/// Residuals at or above `ESCAPE << k` are written as `ESCAPE` one bits
/// followed by the residual in `ESCAPE_BITS` bits. A residual is the
/// difference of two cell values, so it always fits.
const ESCAPE: u64 = 24;
const ESCAPE_BITS: u32 = 34;
const PARAMETER_BITS: u32 = 6;

/// Golomb-Rice coding of the residuals with one parameter per row: the
/// quotient in unary, then the low `k` bits.
fn encode_rice(
    width: CellWidth,
    format: u8,
    residuals: &[u64],
    parameters: &[(u32, u64)],
) -> Vec<u8> {
    let mut out = BitWriter::new(width, format);
    for (row, &(k, _)) in residuals.chunks(SIDE).zip(parameters) {
        out.put(k as u64, PARAMETER_BITS);
        for &residual in row {
            let quotient = residual >> k;
            if quotient < ESCAPE {
                let length = quotient as u32 + 1 + k;
                if length <= 28 {
                    // The ones, the terminating zero and the remainder at once
                    let remainder = residual & ((1u64 << k) - 1);
                    out.put(
                        (remainder << (quotient + 1)) | ((1u64 << quotient) - 1),
                        length,
                    );
                } else {
                    out.put_ones(quotient as u32);
                    out.put(0, 1);
                    out.put(residual & ((1u64 << k) - 1), k);
                }
            } else {
                out.put_ones(ESCAPE as u32);
                out.put(residual, ESCAPE_BITS);
            }
        }
    }
    out.finish()
}

/// The Rice parameter of every row and its coded size in bits.
fn rice_parameters(residuals: &[u64]) -> Vec<(u32, u64)> {
    residuals.chunks(SIDE).map(rice_parameter).collect()
}

/// The size of [`encode_rice`]'s output for the given row parameters.
fn rice_size(parameters: &[(u32, u64)]) -> usize {
    let bits: u64 = parameters
        .iter()
        .map(|&(_, cost)| PARAMETER_BITS as u64 + cost)
        .sum();
    2 + bits.div_ceil(8) as usize
}

/// The parameter with the smallest coded size for a row, searched around the
/// estimate from the mean residual, and that size in bits.
fn rice_parameter(row: &[u64]) -> (u32, u64) {
    let mean = row
        .iter()
        .map(|&residual| residual.min(1 << 40))
        .sum::<u64>()
        / row.len() as u64;
    let estimate = 64 - mean.leading_zeros();
    // The candidates around the estimate; when the residuals are so large that none is left, the parameter is zero
    let first = estimate.saturating_sub(2);
    let last = (estimate + 1).min(ESCAPE_BITS);
    let (first, last) = if first <= last { (first, last) } else { (0, 0) };
    // Their costs, summed in one pass over the row
    let mut costs = [0u64; 4];
    for &residual in row {
        for (offset, cost) in costs.iter_mut().enumerate() {
            let k = first + offset as u32;
            let quotient = residual >> k;
            *cost += if quotient < ESCAPE {
                quotient + 1 + k as u64
            } else {
                ESCAPE + ESCAPE_BITS as u64
            };
        }
    }
    (first..=last)
        .map(|k| (k, costs[(k - first) as usize]))
        .min_by_key(|&(_, cost)| cost)
        .expect("there is at least one candidate")
}

/// A run of zero residuals is written as a zero token followed by the run
/// length minus one.
fn flush_zeros(out: &mut Vec<u8>, zeros: &mut u64) {
    if *zeros > 0 {
        out.push(0);
        put_varint(out, *zeros - 1);
        *zeros = 0;
    }
}

fn decode_predicted(
    width: CellWidth,
    reader: &mut Reader,
    put: &mut impl FnMut(usize, i32),
) -> Result<(), MalformedPlane> {
    let mut zeros = 0u64;
    reconstruct(width, put, |_| {
        if zeros > 0 {
            zeros -= 1;
            return Ok(0);
        }
        match reader.varint()? {
            0 => {
                zeros = reader.varint()?;
                Ok(0)
            }
            token => Ok(token),
        }
    })?;
    if zeros == 0 {
        Ok(())
    } else {
        Err(MalformedPlane)
    }
}

fn decode_rice(
    width: CellWidth,
    data: &[u8],
    put: &mut impl FnMut(usize, i32),
) -> Result<(), MalformedPlane> {
    let mut reader = BitReader::new(data);
    let mut k = 0;
    reconstruct(width, put, |x| {
        if x == 0 {
            k = reader.bits(PARAMETER_BITS)? as u32;
            if k > ESCAPE_BITS {
                return Err(MalformedPlane);
            }
        }
        if let Some(residual) = reader.rice(k) {
            return Ok(residual);
        }
        let quotient = reader.ones(ESCAPE as u32)? as u64;
        if quotient == ESCAPE {
            reader.bits(ESCAPE_BITS)
        } else {
            Ok((quotient << k) | reader.bits(k)?)
        }
    })?;
    reader.finish()
}

/// Decodes the Rice coded residuals of the vertical prediction (see
/// [`vertical_residuals`]) and rebuilds each cell from the two rows above it
/// as its residual is read.
fn decode_vertical_rice(
    width: CellWidth,
    data: &[u8],
    put: &mut impl FnMut(usize, i32),
) -> Result<(), MalformedPlane> {
    let (low, high) = width.range();
    let mut reader = BitReader::new(data);
    // The rows two above, one above and being rebuilt, used in turn
    let mut rows = [[0i64; SIDE]; 3];
    for y in 0..SIDE {
        let k = reader.bits(PARAMETER_BITS)? as u32;
        if k > ESCAPE_BITS {
            return Err(MalformedPlane);
        }
        let [two_above, one_above, current] = &mut rows;
        let mut left = 0;
        for x in 0..SIDE {
            let residual = match reader.rice(k) {
                Some(residual) => residual,
                None => {
                    let quotient = reader.ones(ESCAPE as u32)? as u64;
                    if quotient == ESCAPE {
                        reader.bits(ESCAPE_BITS)?
                    } else {
                        (quotient << k) | reader.bits(k)?
                    }
                }
            };
            let predicted = match y {
                0 => left,
                1 => one_above[x],
                _ => 2 * one_above[x] - two_above[x],
            };
            // The cells before are in range, which keeps the prediction and the
            // residual far from overflowing
            let value = predicted + unzigzag(residual);
            if value < low || value > high {
                return Err(MalformedPlane);
            }
            current[x] = value;
            left = value;
            put(x + y * SIDE, value as i32);
        }
        rows.rotate_left(1);
    }
    reader.finish()
}

/// Rebuilds the cells from their zig-zag coded residuals, which `residual`
/// supplies in row-major order given the column of the cell.
fn reconstruct(
    width: CellWidth,
    put: &mut impl FnMut(usize, i32),
    mut residual: impl FnMut(usize) -> Result<u64, MalformedPlane>,
) -> Result<(), MalformedPlane> {
    // Every value is checked against the width's range as it is decoded, so
    // the neighbours fit in an i32 and the predictions cannot overflow
    let (low, high) = width.range();
    let mut previous = [0i64; SIDE];
    let mut current = [0i64; SIDE];
    for y in 0..SIDE {
        for x in 0..SIDE {
            let predicted = if y == 0 {
                if x == 0 {
                    0
                } else {
                    current[x - 1]
                }
            } else if x == 0 {
                previous[0]
            } else {
                median_edge(current[x - 1], previous[x], previous[x - 1])
            };
            let value = predicted
                .checked_add(unzigzag(residual(x)?))
                .ok_or(MalformedPlane)?;
            if value < low || value > high {
                return Err(MalformedPlane);
            }
            current[x] = value;
            put(x + y * SIDE, value as i32);
        }
        std::mem::swap(&mut previous, &mut current);
    }
    Ok(())
}

/// Writes bits least significant first, after the two header bytes.
struct BitWriter {
    out: Vec<u8>,
    pending: u64,
    count: u32,
}

impl BitWriter {
    fn new(width: CellWidth, format: u8) -> Self {
        let mut out = Vec::with_capacity(CELLS);
        out.push(width as u8);
        out.push(format);
        Self {
            out,
            pending: 0,
            count: 0,
        }
    }

    /// Appends the low `bits` bits of `value` (at most 56 at a time).
    fn put(&mut self, value: u64, bits: u32) {
        if bits > 28 {
            self.put(value & ((1 << 28) - 1), 28);
            self.put(value >> 28, bits - 28);
            return;
        }
        self.pending |= (value & ((1u64 << bits) - 1)) << self.count;
        self.count += bits;
        while self.count >= 8 {
            self.out.push(self.pending as u8);
            self.pending >>= 8;
            self.count -= 8;
        }
    }

    fn put_ones(&mut self, mut count: u32) {
        while count > 0 {
            let bits = count.min(28);
            self.put((1u64 << bits) - 1, bits);
            count -= bits;
        }
    }

    fn finish(mut self) -> Vec<u8> {
        if self.count > 0 {
            self.out.push(self.pending as u8);
        }
        self.out
    }
}

struct BitReader<'a> {
    data: &'a [u8],
    position: usize,
    pending: u64,
    count: u32,
}

impl<'a> BitReader<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self {
            data,
            position: 2,
            pending: 0,
            count: 0,
        }
    }

    /// Loads whole bytes until at least 57 bits are pending or the data ends.
    fn refill(&mut self) {
        while self.count <= 56 {
            let Some(&byte) = self.data.get(self.position) else {
                return;
            };
            self.position += 1;
            self.pending |= (byte as u64) << self.count;
            self.count += 8;
        }
    }

    fn bits(&mut self, bits: u32) -> Result<u64, MalformedPlane> {
        if bits > 28 {
            let low = self.bits(28)?;
            return Ok(low | (self.bits(bits - 28)? << 28));
        }
        if self.count < bits {
            self.refill();
            if self.count < bits {
                return Err(MalformedPlane);
            }
        }
        let value = self.pending & ((1u64 << bits) - 1);
        self.pending >>= bits;
        self.count -= bits;
        Ok(value)
    }

    /// A Golomb-Rice code with parameter `k` and a quotient below the escape,
    /// read in one step when its bits are already loaded; otherwise `None`,
    /// with nothing consumed, and the code is read by [`Self::ones`] and
    /// [`Self::bits`].
    #[inline]
    fn rice(&mut self, k: u32) -> Option<u64> {
        if self.count <= 56 {
            self.refill();
        }
        let quotient = self.pending.trailing_ones();
        let length = quotient + 1 + k;
        if (quotient as u64) >= ESCAPE || length > self.count {
            return None;
        }
        let remainder = (self.pending >> (quotient + 1)) & ((1u64 << k) - 1);
        self.pending >>= length;
        self.count -= length;
        Some(((quotient as u64) << k) | remainder)
    }

    /// Counts one bits up to `limit`, consuming the terminating zero bit if
    /// the count stays below the limit.
    fn ones(&mut self, limit: u32) -> Result<u32, MalformedPlane> {
        let mut count = 0;
        loop {
            if self.count == 0 {
                self.refill();
                if self.count == 0 {
                    return Err(MalformedPlane);
                }
            }
            let run = self
                .pending
                .trailing_ones()
                .min(self.count)
                .min(limit - count);
            self.pending >>= run;
            self.count -= run;
            count += run;
            if count == limit {
                return Ok(count);
            }
            if self.count > 0 {
                // The next bit is the terminating zero
                self.pending >>= 1;
                self.count -= 1;
                return Ok(count);
            }
        }
    }

    /// Accepts only zero padding after the last code.
    fn finish(self) -> Result<(), MalformedPlane> {
        if self.position == self.data.len() && self.count < 8 && self.pending == 0 {
            Ok(())
        } else {
            Err(MalformedPlane)
        }
    }
}

fn zigzag(value: i64) -> u64 {
    ((value << 1) ^ (value >> 63)) as u64
}

fn unzigzag(value: u64) -> i64 {
    ((value >> 1) as i64) ^ -((value & 1) as i64)
}

fn put_varint(out: &mut Vec<u8>, mut value: u64) {
    while value >= 0x80 {
        out.push((value as u8) | 0x80);
        value >>= 7;
    }
    out.push(value as u8);
}

fn put_value(out: &mut Vec<u8>, width: CellWidth, value: i32) {
    out.extend_from_slice(&value.to_le_bytes()[..width.bytes()]);
}

struct Reader<'a> {
    data: &'a [u8],
    position: usize,
}

impl Reader<'_> {
    fn byte(&mut self) -> Result<u8, MalformedPlane> {
        let byte = *self.data.get(self.position).ok_or(MalformedPlane)?;
        self.position += 1;
        Ok(byte)
    }

    fn value(&mut self, width: CellWidth) -> Result<i32, MalformedPlane> {
        let bytes = self
            .data
            .get(self.position..self.position + width.bytes())
            .ok_or(MalformedPlane)?;
        self.position += width.bytes();
        Ok(match width {
            CellWidth::Byte => bytes[0] as i32,
            CellWidth::Short => u16::from_le_bytes([bytes[0], bytes[1]]) as i32,
            CellWidth::Int => i32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]),
        })
    }

    fn varint(&mut self) -> Result<u64, MalformedPlane> {
        let mut value = 0u64;
        for shift in (0..64).step_by(7) {
            let byte = self.byte()?;
            value |= ((byte & 0x7f) as u64) << shift;
            if byte & 0x80 == 0 {
                return Ok(value);
            }
        }
        Err(MalformedPlane)
    }
}

#[cfg(test)]
mod tests {

    #[test]
    fn edges_read_back_without_decoding_the_plane() {
        let mut state = 0x2545_f491_4f6c_dd1du64;
        let mut next = || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            state
        };
        for (width, round) in [CellWidth::Short, CellWidth::Int, CellWidth::Byte]
            .into_iter()
            .flat_map(|width| (0..20).map(move |round| (width, round)))
        {
            // Smooth planes, noisy planes and the extreme values of each width
            let cells: Vec<i32> = (0..CELLS)
                .map(|cell| match round % 3 {
                    0 => ((cell % SIDE) * 37 + (cell / SIDE) * 11) as i32 * 256,
                    1 => next() as i32,
                    _ => {
                        if next() % 2 == 0 {
                            i32::MIN
                        } else {
                            i32::MAX
                        }
                    }
                })
                .collect();
            let edges = encode_edges(width, &cells);
            let mut decoded = vec![0i32; CELLS];
            decode(&encode(width, &cells), |index, value| {
                decoded[index] = value
            })
            .unwrap();
            let mut out = [0i32; SIDE];
            for edge in 0..EDGES {
                decode_edge(width, &edges, edge, &mut out).unwrap();
                for (position, &value) in out.iter().enumerate() {
                    assert_eq!(
                        decoded[edge_cell(edge, position)],
                        value,
                        "{width:?} edge {edge}"
                    );
                }
            }
            assert_eq!(
                Err(MalformedPlane),
                decode_edge(width, &edges, EDGES, &mut out)
            );
            assert_eq!(
                Err(MalformedPlane),
                decode_edge(width, &edges[..edges.len() - 1], EDGES - 1, &mut out)
            );
        }
    }

    use super::*;

    /// The parameter search, written out as one pass per candidate.
    fn rice_parameter_reference(row: &[u64]) -> (u32, u64) {
        let mean = row
            .iter()
            .map(|&residual| residual.min(1 << 40))
            .sum::<u64>()
            / row.len() as u64;
        let estimate = 64 - mean.leading_zeros();
        let cost = |k: u32| -> u64 {
            row.iter()
                .map(|&residual| {
                    let quotient = residual >> k;
                    if quotient < ESCAPE {
                        quotient + 1 + k as u64
                    } else {
                        ESCAPE + ESCAPE_BITS as u64
                    }
                })
                .sum()
        };
        (estimate.saturating_sub(2)..=(estimate + 1).min(ESCAPE_BITS))
            .map(|k| (k, cost(k)))
            .min_by_key(|&(_, cost)| cost)
            .unwrap_or((0, cost(0)))
    }

    #[test]
    fn rice_parameters_match_the_search_one_candidate_at_a_time() {
        let mut next = noise(41);
        for magnitude in [0u32, 1, 3, 8, 15, 24, 33, 38, 42, 63] {
            for _ in 0..20 {
                let row: Vec<u64> = (0..SIDE)
                    .map(|_| {
                        let value = next();
                        if magnitude == 0 {
                            0
                        } else {
                            value >> (64 - magnitude)
                        }
                    })
                    .collect();
                assert_eq!(
                    rice_parameter(&row),
                    rice_parameter_reference(&row),
                    "magnitude {magnitude}"
                );
            }
        }
    }

    #[test]
    fn varint_sizes_count_seven_bit_groups() {
        // A varint holds seven bits per byte, and zero takes one byte
        assert_eq!(varint_size(0), 1);
        for bits in 1..=64u32 {
            let largest = if bits == 64 {
                u64::MAX
            } else {
                (1u64 << bits) - 1
            };
            let expected = bits.div_ceil(7) as usize;
            assert_eq!(varint_size(largest), expected, "{bits} bits");
            assert_eq!(varint_size(1u64 << (bits - 1)), expected, "{bits} bits");
        }
    }

    fn round_trip(width: CellWidth, cells: &[i32]) -> usize {
        let encoded = encode(width, cells);
        let mut decoded = vec![i32::MIN; CELLS];
        assert_eq!(
            decode(&encoded, |index, value| decoded[index] = value),
            Ok(width)
        );
        for (index, (&cell, &value)) in cells.iter().zip(&decoded).enumerate() {
            assert_eq!(width.normalise(cell), value, "cell {index}");
        }
        encoded.len()
    }

    fn plane(mut f: impl FnMut(usize, usize) -> i32) -> Vec<i32> {
        (0..CELLS)
            .map(|index| f(index % SIDE, index / SIDE))
            .collect()
    }

    /// A small deterministic generator, so tests need no external crates.
    fn noise(seed: u64) -> impl FnMut() -> u64 {
        let mut state = seed;
        move || {
            state ^= state << 13;
            state ^= state >> 7;
            state ^= state << 17;
            state
        }
    }

    #[test]
    fn uniform_planes_take_a_few_bytes() {
        assert_eq!(round_trip(CellWidth::Byte, &vec![62; CELLS]), 3);
        assert_eq!(round_trip(CellWidth::Short, &vec![0xffff; CELLS]), 4);
        assert_eq!(round_trip(CellWidth::Int, &vec![-16_384; CELLS]), 6);
    }

    #[test]
    fn palettes_cover_every_index_width() {
        for count in [2, 3, 4, 5, 16, 17, 255, 256] {
            let cells = plane(|x, y| ((x * 7 + y * 13) % count) as i32 * 3);
            let size = round_trip(CellWidth::Byte, &cells);
            assert!(
                size <= 3 + count + CELLS * index_bits(count) / 8,
                "{count} values: {size}"
            );
        }
    }

    #[test]
    fn smooth_tall_heights_compress_well() {
        // Quantised heights (1/256 block units) of rolling terrain
        let cells = plane(|x, y| {
            let height = 64.0 + 20.0 * ((x as f64) / 17.0).sin() + 12.0 * ((y as f64) / 23.0).cos();
            (height * 256.0) as i32
        });
        let size = round_trip(CellWidth::Int, &cells);
        assert!(size < CELLS * 2, "{size} bytes for smooth heights");
    }

    #[test]
    fn noisy_heights_use_rice_coding() {
        // Rolling terrain with up to half a block of noise in 1/256 block units
        let mut next = noise(3);
        let cells = plane(|x, y| {
            let height = 64.0 + 20.0 * ((x as f64) / 17.0).sin() + 12.0 * ((y as f64) / 23.0).cos();
            (height * 256.0) as i32 + (next() % 256) as i32 - 128
        });
        let encoded = encode(CellWidth::Int, &cells);
        assert_eq!(encoded[1], PREDICTED_RICE);
        let size = round_trip(CellWidth::Int, &cells);
        assert!(size < CELLS * 3 / 2, "{size} bytes for noisy heights");
    }

    #[test]
    fn sloping_heights_use_the_vertical_prediction() {
        // Heights in 1/256 block units that keep rising and falling smoothly in both directions, as generated terrain
        // does, which the straight line through the two rows above predicts better than the median of the neighbours
        let cells = plane(|x, y| {
            let height = 70.0
                + 30.0 * ((x as f64) / 41.0).sin() * ((y as f64) / 29.0).cos()
                + (y as f64) * 0.37;
            (height * 256.0) as i32
        });
        let encoded = encode(CellWidth::Int, &cells);
        assert_eq!(encoded[1], VERTICAL_RICE);
        round_trip(CellWidth::Int, &cells);
        for width in [CellWidth::Byte, CellWidth::Short] {
            let narrow: Vec<i32> = cells
                .iter()
                .map(|&cell| width.normalise(cell >> 4))
                .collect();
            round_trip(width, &narrow);
        }
    }

    #[test]
    fn vertical_streams_are_checked() {
        let cells = plane(|x, y| {
            ((70.0 + 30.0 * ((x as f64) / 41.0).sin() * ((y as f64) / 29.0).cos()) * 256.0) as i32
        });
        let encoded = encode(CellWidth::Int, &cells);
        assert_eq!(encoded[1], VERTICAL_RICE);
        let ignore = |_: usize, _: i32| {};
        assert_eq!(
            decode(&encoded[..encoded.len() - 1], ignore),
            Err(MalformedPlane)
        );
        let mut padded = encoded.clone();
        padded.push(0);
        assert_eq!(decode(&padded, ignore), Err(MalformedPlane));
        let mut bad = encoded.clone();
        bad[2] |= 0x3f;
        assert_eq!(decode(&bad, ignore), Err(MalformedPlane));
        // The same stream read as bytes rebuilds values out of their range
        let mut narrow = encoded;
        narrow[0] = CellWidth::Byte as u8;
        assert_eq!(decode(&narrow, ignore), Err(MalformedPlane));
    }

    #[test]
    fn extreme_vertical_residuals_fit_the_escape() {
        // Rows alternating between the extremes of an int extend to predictions far outside its range, and still
        // leave residuals the escape code holds
        let cells = plane(|_, y| if y % 2 == 0 { i32::MIN } else { i32::MAX });
        let residuals = vertical_residuals(CellWidth::Int, &cells);
        assert!(residuals
            .iter()
            .all(|&residual| residual < 1 << ESCAPE_BITS));
        let parameters = rice_parameters(&residuals);
        let encoded = encode_rice(CellWidth::Int, VERTICAL_RICE, &residuals, &parameters);
        let mut decoded = vec![0; CELLS];
        assert_eq!(
            decode(&encoded, |index, value| decoded[index] = value),
            Ok(CellWidth::Int)
        );
        assert_eq!(cells, decoded);
    }

    #[test]
    fn rice_streams_must_be_complete_and_zero_padded() {
        let mut next = noise(5);
        let cells = plane(|x, _| (x as i32) * 300 + (next() % 1000) as i32);
        let encoded = encode(CellWidth::Int, &cells);
        assert_eq!(encoded[1], PREDICTED_RICE);
        let ignore = |_: usize, _: i32| {};
        assert_eq!(
            decode(&encoded[..encoded.len() - 1], ignore),
            Err(MalformedPlane)
        );
        let mut padded = encoded.clone();
        padded.push(0);
        assert_eq!(decode(&padded, ignore), Err(MalformedPlane));
        // A row parameter beyond the escape width
        let mut bad = encoded.clone();
        bad[2] |= 0x3f;
        assert_eq!(decode(&bad, ignore), Err(MalformedPlane));
    }

    #[test]
    fn flat_regions_collapse_into_runs() {
        let cells = plane(|x, y| {
            if x < 64 {
                62 * 256
            } else {
                (62 * 256) + (y as i32) * 256
            }
        });
        let size = round_trip(CellWidth::Short, &cells);
        assert!(size < 1024, "{size} bytes");
    }

    #[test]
    fn noise_falls_back_to_raw_cells() {
        let mut next = noise(0x9e37_79b9_7f4a_7c15);
        let cells: Vec<i32> = (0..CELLS).map(|_| next() as i32).collect();
        assert_eq!(round_trip(CellWidth::Int, &cells), 2 + CELLS * 4);
        let bytes: Vec<i32> = (0..CELLS).map(|_| (next() & 0xff) as i32).collect();
        assert!(round_trip(CellWidth::Byte, &bytes) <= 2 + CELLS);
    }

    #[test]
    fn median_edge_matches_the_loco_i_definition() {
        let definition = |left: i64, up: i64, up_left: i64| {
            let (low, high) = if left < up { (left, up) } else { (up, left) };
            if up_left >= high {
                low
            } else if up_left <= low {
                high
            } else {
                left + up - up_left
            }
        };
        let mut next = noise(7);
        let extremes = [i32::MIN as i64, -1, 0, 1, 255, 65535, i32::MAX as i64];
        for _ in 0..200_000 {
            let mut value = || {
                let bits = next();
                if bits % 5 == 0 {
                    extremes[(bits >> 8) as usize % extremes.len()]
                } else {
                    (bits >> 8) as i64 % 1000 - 500
                }
            };
            let (left, up, up_left) = (value(), value(), value());
            assert_eq!(
                median_edge(left, up, up_left),
                definition(left, up, up_left),
                "left {left} up {up} up_left {up_left}"
            );
        }
    }

    #[test]
    fn extreme_values_round_trip() {
        let ints = plane(|x, y| if (x + y) % 2 == 0 { i32::MIN } else { i32::MAX });
        round_trip(CellWidth::Int, &ints);
        let shorts = plane(|x, _| if x % 3 == 0 { 0xffff } else { 0 });
        round_trip(CellWidth::Short, &shorts);
        // Bits above the cell width are not part of the cell
        let signed_bytes = plane(|x, _| -(x as i32));
        round_trip(CellWidth::Byte, &signed_bytes);
    }

    #[test]
    fn random_walks_round_trip_at_every_width() {
        let mut next = noise(42);
        for width in [CellWidth::Byte, CellWidth::Short, CellWidth::Int] {
            for spread in [1u64, 3, 40, 70_000] {
                let mut value = 0i32;
                let cells: Vec<i32> = (0..CELLS)
                    .map(|_| {
                        value = width.normalise(
                            value.wrapping_add((next() % (2 * spread + 1)) as i32 - spread as i32),
                        );
                        value
                    })
                    .collect();
                round_trip(width, &cells);
            }
        }
    }

    #[test]
    fn malformed_planes_are_rejected() {
        let encoded = encode(CellWidth::Short, &plane(|x, y| (x * y) as i32));
        let ignore = |_: usize, _: i32| {};
        assert_eq!(decode(&[], ignore), Err(MalformedPlane));
        assert_eq!(decode(&[3, 0, 1], ignore), Err(MalformedPlane));
        assert_eq!(decode(&[1, 9], ignore), Err(MalformedPlane));
        assert_eq!(
            decode(&encoded[..encoded.len() - 1], ignore),
            Err(MalformedPlane)
        );
        let mut extended = encoded.clone();
        extended.push(0);
        assert_eq!(decode(&extended, ignore), Err(MalformedPlane));
        // A residual that leaves the cell range
        assert_eq!(
            decode(&[1, PREDICTED, 0xfe, 0xff, 0x0f], ignore),
            Err(MalformedPlane)
        );
    }
}
