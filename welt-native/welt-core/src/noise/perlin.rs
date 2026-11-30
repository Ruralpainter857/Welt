//! A port of `FastPerlin` and `PerlinNoise` from Utils 2.2.0.
//!
//! The floating point operations and the Java `Math.fma` calls are reproduced in
//! `f32` with `mul_add`; the golden Java samples are compared bit for bit.

use std::collections::HashMap;
use std::sync::OnceLock;

const PERLIN_LEVELS: usize = 10_001;
const FACTOR_3D: f64 = 0.482_460_714_276_095_2;
/// Allowance for float rounding when a lattice cell's noise bound decides that no
/// sample in it can reach a threshold.
const CELL_BOUND_MARGIN: f64 = 1.0e-3;

/// Java compatible Perlin noise (period 256) in 1D, 2D and 3D.
#[derive(Clone, Debug)]
pub struct PerlinNoise {
    seed: i64,
    fast: FastPerlin,
}

/// One coordinate of a two-dimensional Perlin sample. A grid can reuse this
/// preparation across every point sharing the same X or Y coordinate.
#[derive(Clone, Copy, Debug, Default)]
pub struct PerlinAxis2D {
    lattice: i32,
    fraction: f32,
    fade: f32,
}

/// The noise bound tables of one column position (see
/// [`PerlinNoise::mark_column_3d_descending_with`]). They depend only on the
/// horizontal coordinates, so every noise sampled at the same position can share
/// them.
#[derive(Clone, Debug)]
pub struct PerlinColumnBounds(CellBounds);

impl PerlinColumnBounds {
    pub fn new(x: PerlinAxis3D, y: PerlinAxis3D) -> Self {
        Self(CellBounds::new(x, y))
    }
}

/// The first position of the lattice cell of every position of an ascending vertical
/// axis, so that scans of parts of the axis find the cells without comparing the
/// lattice of each position with the next.
pub struct PerlinCellStarts(Vec<u32>);

impl PerlinCellStarts {
    /// # Panics
    ///
    /// When the lattices of `z` do not rise, or `z` has more than `u32::MAX` positions.
    pub fn new(z: &[PerlinAxis3D]) -> Self {
        let mut starts = Vec::with_capacity(z.len());
        let mut start = 0;
        for (index, axis) in z.iter().enumerate() {
            if index > 0 && axis.lattice != z[index - 1].lattice {
                assert!(axis.lattice > z[index - 1].lattice, "lattices must rise");
                start = index;
            }
            starts.push(u32::try_from(start).expect("axis too long"));
        }
        Self(starts)
    }
}

/// Precomputed lattice and interpolation data for one 3D Perlin coordinate.
#[derive(Clone, Copy, Debug, Default)]
pub struct PerlinAxis3D {
    lattice: i32,
    fraction: f32,
    fade: f32,
}

/// Reusable hashes for samples along one vertical column of 3D Perlin noise.
/// The horizontal hash chain is fixed; gradient indices are refreshed only
/// when the vertical lattice cell changes.
#[derive(Clone, Copy, Debug, Default)]
pub struct PerlinColumn3D {
    x: PerlinAxis3D,
    y: PerlinAxis3D,
    x0y_hash: i32,
    x1y_hash: i32,
    z_lattice: i32,
    gradients: [u8; 8],
    has_z: bool,
}

impl PerlinAxis3D {
    #[inline]
    fn new(position: f64) -> Self {
        let floor = position.floor();
        let fraction = (position - floor) as f32;
        Self {
            lattice: floor as i32,
            fraction,
            fade: FastPerlin::fade(fraction),
        }
    }
}

#[derive(Clone, Copy, Debug)]
struct PerlinCorners2D {
    h00: i32,
    h01: i32,
    h10: i32,
    h11: i32,
}

/// Prepared lattice hashes and axis fractions for a rectangular 2D sample.
#[derive(Debug)]
pub struct PerlinGrid2D {
    xs: Vec<PerlinAxis2D>,
    ys: Vec<PerlinAxis2D>,
    x_cells: Vec<usize>,
    y_cells: Vec<usize>,
    corners: Vec<PerlinCorners2D>,
    x_cell_count: usize,
}

impl PerlinGrid2D {
    #[inline]
    pub fn get(&self, col: usize, row: usize) -> f32 {
        let corners = self.corners[self.y_cells[row] * self.x_cell_count + self.x_cells[col]];
        (f64::from(FastPerlin::sample_2d_corners(
            self.xs[col],
            self.ys[row],
            corners,
        )) * 0.5) as f32
    }
}

impl PerlinAxis2D {
    #[inline]
    fn new(position: f64) -> Self {
        let floor = position.floor();
        let fraction = (position - floor) as f32;
        Self {
            lattice: floor as i32,
            fraction,
            fade: FastPerlin::fade(fraction),
        }
    }
}

impl PerlinNoise {
    pub fn new(seed: i64) -> Self {
        Self {
            seed,
            fast: FastPerlin::new(seed),
        }
    }

    pub fn seed(&self) -> i64 {
        self.seed
    }

    pub fn set_seed(&mut self, seed: i64) {
        if self.seed != seed {
            self.seed = seed;
            self.fast = FastPerlin::new(seed);
        }
    }

    #[inline]
    pub fn get_perlin_noise_1d(&self, x: f64) -> f32 {
        self.fast.sample_1d(x)
    }

    #[inline]
    pub fn get_perlin_noise_2d(&self, x: f64, y: f64) -> f32 {
        (f64::from(self.fast.sample_2d(x, y)) * 0.5) as f32
    }

    #[inline]
    pub fn prepare_axis_2d(position: f64) -> PerlinAxis2D {
        PerlinAxis2D::new(position)
    }

    #[inline]
    pub fn get_perlin_noise_2d_prepared(&self, x: PerlinAxis2D, y: PerlinAxis2D) -> f32 {
        (f64::from(self.fast.sample_2d_prepared(x, y)) * 0.5) as f32
    }

    pub fn prepare_grid_2d(&self, x_positions: &[f64], y_positions: &[f64]) -> PerlinGrid2D {
        let xs: Vec<_> = x_positions.iter().copied().map(PerlinAxis2D::new).collect();
        let ys: Vec<_> = y_positions.iter().copied().map(PerlinAxis2D::new).collect();
        let (unique_x, x_cells) = unique_lattices(&xs);
        let (unique_y, y_cells) = unique_lattices(&ys);
        let mut corners = Vec::with_capacity(unique_x.len() * unique_y.len());
        for &y in &unique_y {
            for &x in &unique_x {
                corners.push(self.fast.corners_2d(x, y));
            }
        }
        PerlinGrid2D {
            xs,
            ys,
            x_cells,
            y_cells,
            corners,
            x_cell_count: unique_x.len(),
        }
    }

    #[inline]
    pub fn get_perlin_noise_3d(&self, x: f64, y: f64, z: f64) -> f32 {
        (f64::from(self.fast.sample_3d(x, y, z)) * FACTOR_3D) as f32
    }

    #[inline]
    pub fn prepare_axis_3d(position: f64) -> PerlinAxis3D {
        PerlinAxis3D::new(position)
    }

    #[inline]
    pub fn get_perlin_noise_3d_prepared(
        &self,
        x: PerlinAxis3D,
        y: PerlinAxis3D,
        z: PerlinAxis3D,
    ) -> f32 {
        (f64::from(self.fast.sample_3d_prepared(x, y, z)) * FACTOR_3D) as f32
    }

    /// Prepare the material- and column-specific part of a vertical 3D scan.
    #[inline]
    pub fn prepare_column_3d(&self, x: PerlinAxis3D, y: PerlinAxis3D) -> PerlinColumn3D {
        self.fast.prepare_column_3d(x, y)
    }

    /// Sample a vertical point while retaining horizontal hashes and the
    /// current cell's eight gradient indices in `column`.
    #[inline]
    pub fn get_perlin_noise_3d_column_prepared(
        &self,
        column: &mut PerlinColumn3D,
        z: PerlinAxis3D,
    ) -> f32 {
        (f64::from(self.fast.sample_3d_column_prepared(column, z)) * FACTOR_3D) as f32
    }

    /// Scan a prepared column from the last vertical position in `z` down to the
    /// first, setting every position whose entry in `marks` is still zero to `mark`
    /// when its value, as [`Self::get_perlin_noise_3d_column_prepared`] returns it,
    /// is at least `threshold`. Lattice cells whose noise cannot reach the threshold
    /// are skipped without sampling. Returns the number of positions in the cells
    /// that were not skipped, marked or not.
    ///
    /// # Panics
    ///
    /// When `marks` and `z` differ in length.
    pub fn mark_column_3d_descending(
        &self,
        column: &mut PerlinColumn3D,
        z: &[PerlinAxis3D],
        threshold: f32,
        mark: i8,
        marks: &mut [i8],
    ) -> u64 {
        self.mark_column_3d(column, None, z, threshold, mark, marks)
    }

    /// [`Self::mark_column_3d_descending_with`] over the positions `range` of an axis
    /// whose cells are known (`starts`, made from the whole of `z`); `marks` holds
    /// one entry per position of the whole axis.
    ///
    /// # Panics
    ///
    /// When `marks`, `z` and `starts` differ in length, or `range` lies outside them.
    #[allow(clippy::too_many_arguments)]
    pub fn mark_column_3d_range_descending(
        &self,
        column: &mut PerlinColumn3D,
        bounds: &PerlinColumnBounds,
        z: &[PerlinAxis3D],
        starts: &PerlinCellStarts,
        range: std::ops::RangeInclusive<usize>,
        threshold: f32,
        mark: i8,
        marks: &mut [i8],
    ) -> u64 {
        assert!(z.len() == marks.len() && z.len() == starts.0.len());
        let (first, last) = (*range.start(), *range.end());
        let window = Self::window(threshold);
        self.fast.mark_column_3d_descending(
            column,
            Some(&bounds.0),
            &z[first..=last],
            &mut marks[first..=last],
            mark,
            |raw| (f64::from(raw) * FACTOR_3D) as f32 >= threshold,
            window,
            // The cell ending at a position starts where the whole axis says, or at the
            // first position of the range
            |end| (starts.0[first + end - 1] as usize).max(first) - first,
        )
    }

    /// [`Self::mark_column_3d_descending`] with the bound tables of the column's
    /// position prepared by the caller, who may share them between noises.
    ///
    /// # Panics
    ///
    /// When `marks` and `z` differ in length.
    pub fn mark_column_3d_descending_with(
        &self,
        column: &mut PerlinColumn3D,
        bounds: &PerlinColumnBounds,
        z: &[PerlinAxis3D],
        threshold: f32,
        mark: i8,
        marks: &mut [i8],
    ) -> u64 {
        self.mark_column_3d(column, Some(&bounds.0), z, threshold, mark, marks)
    }

    fn mark_column_3d(
        &self,
        column: &mut PerlinColumn3D,
        bounds: Option<&CellBounds>,
        z: &[PerlinAxis3D],
        threshold: f32,
        mark: i8,
        marks: &mut [i8],
    ) -> u64 {
        assert_eq!(z.len(), marks.len());
        self.fast.mark_column_3d_descending(
            column,
            bounds,
            z,
            marks,
            mark,
            |raw| (f64::from(raw) * FACTOR_3D) as f32 >= threshold,
            Self::window(threshold),
            // The positions of a cell are consecutive, since the vertical coordinates
            // rise with the index
            |end| {
                let lattice = z[end - 1].lattice;
                let mut start = end - 1;
                while start > 0 && z[start - 1].lattice == lattice {
                    start -= 1;
                }
                start
            },
        )
    }

    /// The raw values that decide a threshold alone. The bound is exact in real
    /// arithmetic, and the margin is far wider than the rounding error of the few
    /// float operations in a sample or the bound. The same holds for a sample computed
    /// from the cell's linear form, so a value that clears the threshold by the margin
    /// either way decides alone. Rounding outwards keeps the margin whole in f32.
    fn window(threshold: f32) -> DecisionWindow {
        let raw_threshold = f64::from(threshold) / FACTOR_3D;
        DecisionWindow {
            below: round_down(raw_threshold - CELL_BOUND_MARGIN),
            above: round_up(raw_threshold + CELL_BOUND_MARGIN),
        }
    }

    /// Raw `FastPerlin.sampleResult` value, exposed for cross-language parity tests.
    #[doc(hidden)]
    pub fn sample_fast_1d(&self, x: f64) -> f32 {
        self.fast.sample_1d(x)
    }

    /// Raw `FastPerlin.sampleResult` value, exposed for cross-language parity tests.
    #[doc(hidden)]
    pub fn sample_fast_2d(&self, x: f64, y: f64) -> f32 {
        self.fast.sample_2d(x, y)
    }

    /// Raw `FastPerlin.sampleResult` value, exposed for cross-language parity tests.
    #[doc(hidden)]
    pub fn sample_fast_3d(&self, x: f64, y: f64, z: f64) -> f32 {
        self.fast.sample_3d(x, y, z)
    }
}

fn unique_lattices(axes: &[PerlinAxis2D]) -> (Vec<i32>, Vec<usize>) {
    let mut index = HashMap::new();
    let mut unique = Vec::new();
    let mut cells = Vec::with_capacity(axes.len());
    for axis in axes {
        let cell = *index.entry(axis.lattice).or_insert_with(|| {
            let next = unique.len();
            unique.push(axis.lattice);
            next
        });
        cells.push(cell);
    }
    (unique, cells)
}

/// Upper bounds of the noise in the lattice cells of one column.
///
/// For fixed x and y a sample is `(1 - fz) * A(lz) + fz * B(lz)`, where `A` and `B`
/// are the x/y-weighted sums of the gradients of the lower and upper corners. Both
/// are linear in `lz`, and the fade `fz` lies in [0, 1], so no sample in a cell
/// exceeds the largest of `A` and `B` at `lz = 0` and `lz = 1`. The weighted
/// horizontal part and the vertical slope of every corner pair are tabulated per
/// gradient, which reduces the sums of a layer of corners to four lookups; a scan
/// down a column shares each layer between the two cells it bounds.
///
/// The same sums give every sample of the cell in a few operations (see
/// [`CellLines::estimate`]). That value equals the real sample up to float rounding
/// but not bit for bit, since Java evaluates the corners in a different order; it is
/// only used where it decides a threshold with a wide margin.
#[derive(Clone, Debug)]
struct CellBounds {
    /// The weighted horizontal term and the vertical slope of each corner pair, per
    /// gradient, side by side so that a corner costs a single load.
    terms: [[[f32; 2]; 16]; 4],
}

impl CellBounds {
    fn new(x: PerlinAxis3D, y: PerlinAxis3D) -> Self {
        let (lx, ly) = (x.fraction, y.fraction);
        let (fx, fy) = (x.fade, y.fade);
        // Corner pairs in the scalar order: x0y0, x0y1, x1y0, x1y1
        let weights = [
            (1.0 - fx) * (1.0 - fy),
            (1.0 - fx) * fy,
            fx * (1.0 - fy),
            fx * fy,
        ];
        let x_offsets = [lx, lx, lx - 1.0, lx - 1.0];
        let y_offsets = [ly, ly - 1.0, ly, ly - 1.0];
        let mut bounds = Self {
            terms: [[[0.0; 2]; 16]; 4],
        };
        for pair in 0..4 {
            for gradient in 0..16 {
                let components = &GRADIENTS[gradient * 3..gradient * 3 + 3];
                bounds.terms[pair][gradient] = [
                    weights[pair]
                        * (x_offsets[pair] * components[0] + y_offsets[pair] * components[1]),
                    weights[pair] * components[2],
                ];
            }
        }
        bounds
    }

    /// The weighted term and slope summed over the four corners at vertical lattice
    /// position `lattice`, whose horizontal hashes are `hashes`; the lower corners of
    /// the cell at `lattice` and the upper ones of the cell below it.
    #[inline]
    fn corner_sums(&self, perlin: &FastPerlin, hashes: [i32; 4], lattice: i32) -> [f32; 2] {
        let mut sums = [0.0_f32; 2];
        for (pair, &hash) in hashes.iter().enumerate() {
            let gradient = perlin.pair(hash.wrapping_add(lattice)) & 15;
            let term = self.terms[pair][gradient as usize];
            sums[0] += term[0];
            sums[1] += term[1];
        }
        sums
    }

    /// The weighted corner sums of the cell with the given corner gradient indices.
    #[cfg(test)]
    fn lines(&self, gradients: [u8; 8]) -> CellLines {
        let mut sums = [0.0_f32; 4];
        for pair in 0..4 {
            let bottom = self.terms[pair][(gradients[pair * 2] & 15) as usize];
            let top = self.terms[pair][(gradients[pair * 2 + 1] & 15) as usize];
            sums[0] += bottom[0];
            sums[1] += bottom[1];
            sums[2] += top[0];
            sums[3] += top[1];
        }
        CellLines {
            lower: sums[0],
            lower_slope: sums[1],
            upper: sums[2],
            upper_slope: sums[3],
        }
    }
}

/// The sums of one lattice cell of a column: `lower + lower_slope * lz` for its
/// lower corners and `upper + upper_slope * (lz - 1)` for its upper ones.
#[derive(Clone, Copy, Debug, Default)]
struct CellLines {
    lower: f32,
    lower_slope: f32,
    upper: f32,
    upper_slope: f32,
}

impl CellLines {
    /// No sample in the cell exceeds this.
    fn upper_bound(&self) -> f32 {
        // The upper corners see lz - 1, so their sum runs from upper - slope to upper
        let lower_bound = f32::max(self.lower, self.lower + self.lower_slope);
        let upper_bound = f32::max(self.upper - self.upper_slope, self.upper);
        lower_bound.max(upper_bound)
    }

    /// The sample at a vertical position of the cell, up to float rounding.
    #[inline]
    fn estimate(&self, z: PerlinAxis3D) -> f32 {
        let lower = self.lower + self.lower_slope * z.fraction;
        let upper = self.upper + self.upper_slope * (z.fraction - 1.0);
        lower + z.fade * (upper - lower)
    }
}

/// Raw values below `below` certainly miss a threshold and values from `above` up
/// certainly reach it; only those in between need an exact sample.
#[derive(Clone, Copy, Debug)]
struct DecisionWindow {
    below: f32,
    above: f32,
}

/// The largest f32 not above `value`.
fn round_down(value: f64) -> f32 {
    let rounded = value as f32;
    if f64::from(rounded) > value {
        rounded.next_down()
    } else {
        rounded
    }
}

/// The smallest f32 not below `value`.
fn round_up(value: f64) -> f32 {
    let rounded = value as f32;
    if f64::from(rounded) < value {
        rounded.next_up()
    } else {
        rounded
    }
}

#[derive(Clone, Debug)]
struct FastPerlin {
    pairs: [u16; 256],
    #[cfg(target_arch = "x86_64")]
    hardware_fma: bool,
}

impl FastPerlin {
    fn new(seed: i64) -> Self {
        let mut rng = crate::rng::java_random::JavaRandom::new(seed);
        let mut permutation = [0_u8; 256];
        for (i, item) in permutation.iter_mut().enumerate() {
            *item = i as u8;
        }
        for i in 0..256 {
            let j = rng.next_int_bound((256 - i) as i32) as usize;
            permutation.swap(255 - i, j);
        }
        let mut pairs = [0_u16; 256];
        for i in 0..256 {
            pairs[i] = u16::from(permutation[i]) | (u16::from(permutation[(i + 1) & 255]) << 8);
        }
        Self {
            pairs,
            #[cfg(target_arch = "x86_64")]
            hardware_fma: supports_hardware_fma(),
        }
    }

    #[inline]
    fn pair(&self, index: i32) -> i32 {
        i32::from(self.pairs[(index as u32 & 255) as usize])
    }

    fn sample_1d(&self, x: f64) -> f32 {
        let floor_x = x.floor();
        let lx = (x - floor_x) as f32;
        let px = self.pair(floor_x as i32);
        Self::lerp(
            Self::fade(lx),
            Self::grad_1d(self.pair(self.pair(px)), lx),
            Self::grad_1d(self.pair(self.pair(px >> 8)), lx - 1.0),
        )
    }

    fn sample_2d(&self, x: f64, y: f64) -> f32 {
        self.sample_2d_prepared(PerlinAxis2D::new(x), PerlinAxis2D::new(y))
    }

    #[inline]
    fn sample_2d_prepared(&self, x: PerlinAxis2D, y: PerlinAxis2D) -> f32 {
        Self::sample_2d_corners(x, y, self.corners_2d(x.lattice, y.lattice))
    }

    #[inline]
    fn corners_2d(&self, x: i32, y: i32) -> PerlinCorners2D {
        let px = self.pair(x);
        let x0y = self.pair(px.wrapping_add(y));
        let x1y = self.pair((px >> 8).wrapping_add(y));
        PerlinCorners2D {
            h00: self.pair(x0y),
            h01: self.pair(x0y >> 8),
            h10: self.pair(x1y),
            h11: self.pair(x1y >> 8),
        }
    }

    #[inline]
    fn sample_2d_corners(x: PerlinAxis2D, y: PerlinAxis2D, corners: PerlinCorners2D) -> f32 {
        Self::lerp(
            x.fade,
            Self::lerp(
                y.fade,
                Self::grad_2d(corners.h00, x.fraction, y.fraction),
                Self::grad_2d(corners.h01, x.fraction, y.fraction - 1.0),
            ),
            Self::lerp(
                y.fade,
                Self::grad_2d(corners.h10, x.fraction - 1.0, y.fraction),
                Self::grad_2d(corners.h11, x.fraction - 1.0, y.fraction - 1.0),
            ),
        )
    }

    fn sample_3d(&self, x: f64, y: f64, z: f64) -> f32 {
        self.sample_3d_prepared(
            PerlinAxis3D::new(x),
            PerlinAxis3D::new(y),
            PerlinAxis3D::new(z),
        )
    }

    fn sample_3d_prepared(&self, x: PerlinAxis3D, y: PerlinAxis3D, z: PerlinAxis3D) -> f32 {
        let x_hash = self.pair(x.lattice);
        let x0y_hash = self.pair(x_hash.wrapping_add(y.lattice));
        let x1y_hash = self.pair((x_hash >> 8).wrapping_add(y.lattice));
        let gradients = Self::gradient_indices(x0y_hash, x1y_hash, z.lattice, self);
        self.sample_3d_with_gradients(x, y, z, gradients)
    }

    #[inline]
    fn prepare_column_3d(&self, x: PerlinAxis3D, y: PerlinAxis3D) -> PerlinColumn3D {
        let x_hash = self.pair(x.lattice);
        PerlinColumn3D {
            x,
            y,
            x0y_hash: self.pair(x_hash.wrapping_add(y.lattice)),
            x1y_hash: self.pair((x_hash >> 8).wrapping_add(y.lattice)),
            z_lattice: 0,
            gradients: [0; 8],
            has_z: false,
        }
    }

    #[inline]
    fn sample_3d_column_prepared(&self, column: &mut PerlinColumn3D, z: PerlinAxis3D) -> f32 {
        if !column.has_z || column.z_lattice != z.lattice {
            column.gradients =
                Self::gradient_indices(column.x0y_hash, column.x1y_hash, z.lattice, self);
            column.z_lattice = z.lattice;
            column.has_z = true;
        }
        self.sample_3d_with_gradients(column.x, column.y, z, column.gradients)
    }

    #[allow(clippy::too_many_arguments)]
    fn mark_column_3d_descending(
        &self,
        column: &mut PerlinColumn3D,
        shared_bounds: Option<&CellBounds>,
        z: &[PerlinAxis3D],
        marks: &mut [i8],
        mark: i8,
        accept: impl Fn(f32) -> bool,
        window: DecisionWindow,
        cell_start: impl Fn(usize) -> usize,
    ) -> u64 {
        let bounds = match shared_bounds {
            Some(bounds) => bounds,
            None => &CellBounds::new(column.x, column.y),
        };
        let hashes = [
            column.x0y_hash,
            column.x0y_hash >> 8,
            column.x1y_hash,
            column.x1y_hash >> 8,
        ];
        let mut samples = 0;
        // The upper corners of a cell are the lower corners of the cell above it, so
        // the sums of the cell scanned before are reused when it lies just above
        let mut above: Option<(i32, [f32; 2])> = None;
        // One lattice cell at a time, from the top down
        let mut end = z.len();
        while end > 0 {
            let lattice = z[end - 1].lattice;
            let start = cell_start(end);
            let cell = start..end;
            end = start;
            let lower = bounds.corner_sums(self, hashes, lattice);
            let upper = match above {
                Some((above_lattice, sums)) if above_lattice == lattice.wrapping_add(1) => sums,
                _ => bounds.corner_sums(self, hashes, lattice.wrapping_add(1)),
            };
            above = Some((lattice, lower));
            let lines = CellLines {
                lower: lower[0],
                lower_slope: lower[1],
                upper: upper[0],
                upper_slope: upper[1],
            };
            if lines.upper_bound() < window.below {
                continue;
            }
            samples += cell.len() as u64;
            for index in cell.rev() {
                let axis = z[index];
                let estimate = lines.estimate(axis);
                // Most samples miss the threshold by far, so whether an earlier material
                // already took the block is only looked at for the others
                if estimate < window.below || marks[index] != 0 {
                    continue;
                }
                let accepted = if estimate >= window.above {
                    true
                } else {
                    if !column.has_z || column.z_lattice != lattice {
                        column.gradients =
                            Self::gradient_indices(column.x0y_hash, column.x1y_hash, lattice, self);
                        column.z_lattice = lattice;
                        column.has_z = true;
                    }
                    accept(self.sample_3d_with_gradients(
                        column.x,
                        column.y,
                        axis,
                        column.gradients,
                    ))
                };
                if accepted {
                    marks[index] = mark;
                }
            }
        }
        samples
    }

    #[inline]
    fn gradient_indices(x0y: i32, x1y: i32, bz: i32, perlin: &Self) -> [u8; 8] {
        let x0y0z = perlin.pair(x0y.wrapping_add(bz));
        let x0y1z = perlin.pair((x0y >> 8).wrapping_add(bz));
        let x1y0z = perlin.pair(x1y.wrapping_add(bz));
        let x1y1z = perlin.pair((x1y >> 8).wrapping_add(bz));
        [
            (x0y0z & 15) as u8,
            ((x0y0z >> 8) & 15) as u8,
            (x0y1z & 15) as u8,
            ((x0y1z >> 8) & 15) as u8,
            (x1y0z & 15) as u8,
            ((x1y0z >> 8) & 15) as u8,
            (x1y1z & 15) as u8,
            ((x1y1z >> 8) & 15) as u8,
        ]
    }

    fn sample_3d_with_gradients(
        &self,
        x: PerlinAxis3D,
        y: PerlinAxis3D,
        z: PerlinAxis3D,
        gradients: [u8; 8],
    ) -> f32 {
        #[cfg(target_arch = "x86_64")]
        if self.hardware_fma {
            // SAFETY: the flag is set only after runtime detection of FMA support.
            return unsafe { self.sample_3d_prepared_hardware_fma(x, y, z, gradients) };
        }
        self.sample_3d_prepared_portable(x, y, z, gradients)
    }

    #[cfg(target_arch = "x86_64")]
    #[target_feature(enable = "fma")]
    unsafe fn sample_3d_prepared_hardware_fma(
        &self,
        x: PerlinAxis3D,
        y: PerlinAxis3D,
        z: PerlinAxis3D,
        gradients: [u8; 8],
    ) -> f32 {
        use std::arch::x86_64::{_mm_cvtss_f32, _mm_fmadd_ss, _mm_set_ss};
        macro_rules! fma {
            ($a:expr, $b:expr, $c:expr) => {{
                _mm_cvtss_f32(_mm_fmadd_ss(_mm_set_ss($a), _mm_set_ss($b), _mm_set_ss($c)))
            }};
        }
        let lerp = |progress: f32, a: f32, b: f32| fma!(b - a, progress, a);
        let grad = |hash: u8, gx: f32, gy: f32, gz: f32| {
            let index = hash as usize * 3;
            fma!(
                gx,
                GRADIENTS[index],
                fma!(gy, GRADIENTS[index + 1], gz * GRADIENTS[index + 2])
            )
        };

        let lx = x.fraction;
        let ly = y.fraction;
        let lz = z.fraction;
        let py = y.fade;
        let pz = z.fade;
        lerp(
            x.fade,
            lerp(
                py,
                lerp(
                    pz,
                    grad(gradients[0], lx, ly, lz),
                    grad(gradients[1], lx, ly, lz - 1.0),
                ),
                lerp(
                    pz,
                    grad(gradients[2], lx, ly - 1.0, lz),
                    grad(gradients[3], lx, ly - 1.0, lz - 1.0),
                ),
            ),
            lerp(
                py,
                lerp(
                    pz,
                    grad(gradients[4], lx - 1.0, ly, lz),
                    grad(gradients[5], lx - 1.0, ly, lz - 1.0),
                ),
                lerp(
                    pz,
                    grad(gradients[6], lx - 1.0, ly - 1.0, lz),
                    grad(gradients[7], lx - 1.0, ly - 1.0, lz - 1.0),
                ),
            ),
        )
    }

    #[inline]
    fn sample_3d_prepared_portable(
        &self,
        x: PerlinAxis3D,
        y: PerlinAxis3D,
        z: PerlinAxis3D,
        gradients: [u8; 8],
    ) -> f32 {
        let lx = x.fraction;
        let ly = y.fraction;
        let lz = z.fraction;
        let py = y.fade;
        let pz = z.fade;
        Self::lerp(
            x.fade,
            Self::lerp(
                py,
                Self::lerp(
                    pz,
                    Self::grad_3d(i32::from(gradients[0]), lx, ly, lz),
                    Self::grad_3d(i32::from(gradients[1]), lx, ly, lz - 1.0),
                ),
                Self::lerp(
                    pz,
                    Self::grad_3d(i32::from(gradients[2]), lx, ly - 1.0, lz),
                    Self::grad_3d(i32::from(gradients[3]), lx, ly - 1.0, lz - 1.0),
                ),
            ),
            Self::lerp(
                py,
                Self::lerp(
                    pz,
                    Self::grad_3d(i32::from(gradients[4]), lx - 1.0, ly, lz),
                    Self::grad_3d(i32::from(gradients[5]), lx - 1.0, ly, lz - 1.0),
                ),
                Self::lerp(
                    pz,
                    Self::grad_3d(i32::from(gradients[6]), lx - 1.0, ly - 1.0, lz),
                    Self::grad_3d(i32::from(gradients[7]), lx - 1.0, ly - 1.0, lz - 1.0),
                ),
            ),
        )
    }

    #[inline]
    fn fade(v: f32) -> f32 {
        v * v * v * java_fma_f32(v, java_fma_f32(v, 6.0, -15.0), 10.0)
    }

    #[inline]
    fn lerp(progress: f32, a: f32, b: f32) -> f32 {
        java_fma_f32(b - a, progress, a)
    }

    #[inline]
    fn grad_1d(hash: i32, x: f32) -> f32 {
        x * GRADIENTS[(hash as usize & 15) * 3]
    }

    #[inline]
    fn grad_2d(hash: i32, x: f32, y: f32) -> f32 {
        let i = (hash as usize & 15) * 3;
        java_fma_f32(x, GRADIENTS[i], y * GRADIENTS[i + 1])
    }

    #[inline]
    fn grad_3d(hash: i32, x: f32, y: f32, z: f32) -> f32 {
        let i = (hash as usize & 15) * 3;
        java_fma_f32(
            x,
            GRADIENTS[i],
            java_fma_f32(y, GRADIENTS[i + 1], z * GRADIENTS[i + 2]),
        )
    }
}

#[cfg(target_arch = "x86_64")]
fn supports_hardware_fma() -> bool {
    std::arch::is_x86_feature_detected!("fma")
}

/// Emulates Java's `Math.fma(float, float, float)` with a single final f32 rounding.
///
/// Some Windows GNU libm/toolchain combinations produce a different f32 result from
/// Java's implementation for `f32::mul_add`; f64 exactly carries the f32 product and
/// the addend through the relevant rounding range before the final cast.
#[inline]
fn java_fma_f32(a: f32, b: f32, c: f32) -> f32 {
    (f64::from(a) * f64::from(b) + f64::from(c)) as f32
}

const GRADIENTS: [f32; 48] = [
    1., 1., 0., -1., 1., 0., 1., -1., 0., -1., -1., 0., 1., 0., 1., -1., 0., 1., 1., 0., -1., -1.,
    0., -1., 0., 1., 1., 0., -1., 1., 0., 1., -1., 0., -1., -1., 1., 1., 0., 0., -1., 1., -1., 1.,
    0., 0., -1., -1.,
];

fn levels() -> &'static [f32] {
    static LEVELS: OnceLock<Vec<f32>> = OnceLock::new();
    LEVELS.get_or_init(|| {
        let values: Vec<f32> = include_str!("../../../../docs/welt/reference/noiselevels.txt")
            .split(|c: char| c == ',' || c.is_ascii_whitespace())
            .filter(|token| !token.is_empty())
            .map(|token| {
                token
                    .trim_end_matches('f')
                    .parse::<f32>()
                    .expect("invalid reference noiselevels token")
            })
            .collect();
        assert_eq!(
            values.len(),
            PERLIN_LEVELS,
            "unexpected number of Perlin noise levels"
        );
        values
    })
}

/// Maps a 0..=1000 promillage to the Java Utils 2.2.0 noise quantile table.
pub fn get_level_for_promillage(mut promillage: f32) -> f32 {
    assert!(
        !(promillage < 0.0 || promillage > 1000.0),
        "promillage outside [0, 1000]"
    );
    promillage *= 10.0;
    let integer = promillage as i32;
    let table = levels();
    if promillage == integer as f32 {
        table[integer as usize]
    } else {
        let lower = table[integer as usize];
        lower + (table[(integer + 1) as usize] - lower) * (promillage - integer as f32)
    }
}

#[cfg(test)]
mod tests {
    use super::{
        get_level_for_promillage, CellBounds, PerlinCellStarts, PerlinColumnBounds, PerlinNoise,
        CELL_BOUND_MARGIN,
    };
    use crate::noise::RandomField;
    use std::collections::HashMap;

    #[test]
    fn noiselevels_has_expected_domain_and_range() {
        assert!(get_level_for_promillage(0.0).is_finite());
        assert!(get_level_for_promillage(1000.0).is_finite());
        assert!(std::panic::catch_unwind(|| get_level_for_promillage(-0.1)).is_err());
        assert!(std::panic::catch_unwind(|| get_level_for_promillage(1000.1)).is_err());
    }

    #[test]
    fn seed_reset_is_idempotent_and_changes_noise() {
        let mut noise = PerlinNoise::new(17);
        let first = noise.get_perlin_noise_2d(12.25, -91.75).to_bits();
        noise.set_seed(17);
        assert_eq!(first, noise.get_perlin_noise_2d(12.25, -91.75).to_bits());
        noise.set_seed(18);
        assert_ne!(first, noise.get_perlin_noise_2d(12.25, -91.75).to_bits());
    }

    #[test]
    fn coordinates_repeat_after_256() {
        let noise = PerlinNoise::new(123);
        assert_eq!(
            noise.get_perlin_noise_2d(-3.25, 7.5).to_bits(),
            noise.get_perlin_noise_2d(252.75, 263.5).to_bits()
        );
    }

    #[test]
    fn prepared_column_matches_individual_samples_across_vertical_cells() {
        let noise = PerlinNoise::new(0x1234_5678);
        let x = PerlinNoise::prepare_axis_3d(-17.375);
        let y = PerlinNoise::prepare_axis_3d(42.625);
        let mut column = noise.prepare_column_3d(x, y);
        for z in [
            9.75, 9.5, 9.25, 8.99, 8.75, 8.5, 8.25, 8.01, 7.75, 7.5, 7.25, 9.25, -0.125, -0.25,
            -0.375, -1.125, -1.25,
        ] {
            let z = PerlinNoise::prepare_axis_3d(z);
            assert_eq!(
                noise
                    .get_perlin_noise_3d_column_prepared(&mut column, z)
                    .to_bits(),
                noise.get_perlin_noise_3d_prepared(x, y, z).to_bits(),
                "column context differs at z={}",
                z.lattice as f32 + z.fraction,
            );
        }
    }

    #[test]
    fn column_marking_reproduces_every_sample_exactly() {
        // A threshold equal to the sample must mark it and the next float above must
        // not, which pins each value the scan computes to the scalar value bit for bit
        for seed in [-0x1234_5678, 0, 0x3141_5926, i64::MAX - 3] {
            let noise = PerlinNoise::new(seed);
            for x in [-131_073.25, -16.411, -0.125, 0.0, 19.875, 131_072.5] {
                for y in [-257.75, -4.099, 0.0, 13.25, 4097.125] {
                    let x = PerlinNoise::prepare_axis_3d(x);
                    let y = PerlinNoise::prepare_axis_3d(y);
                    let mut column = noise.prepare_column_3d(x, y);
                    for step in (-260..260).rev() {
                        let z = [PerlinNoise::prepare_axis_3d(f64::from(
                            step as f32 / 4.099_f32,
                        ))];
                        let expected = noise.get_perlin_noise_3d_prepared(x, y, z[0]);
                        let mut marks = [0_i8];
                        assert_eq!(
                            noise.mark_column_3d_descending(
                                &mut column,
                                &z,
                                expected,
                                3,
                                &mut marks
                            ),
                            1
                        );
                        assert_eq!(marks, [3], "value below scalar result at step {step}");
                        let mut marks = [0_i8];
                        noise.mark_column_3d_descending(
                            &mut column,
                            &z,
                            expected.next_up(),
                            3,
                            &mut marks,
                        );
                        assert_eq!(marks, [0], "value above scalar result at step {step}");
                    }
                }
            }
        }
    }

    #[test]
    fn range_marking_with_known_cells_matches_marking_the_part() {
        let noise = PerlinNoise::new(-5);
        let x = PerlinNoise::prepare_axis_3d(41.75 / 4.099);
        let y = PerlinNoise::prepare_axis_3d(-7.5 / 4.099);
        let bounds = PerlinColumnBounds::new(x, y);
        let z: Vec<_> = (-64..320)
            .map(|level| PerlinNoise::prepare_axis_3d(f64::from(level as f32 / 4.099_f32)))
            .collect();
        let starts = PerlinCellStarts::new(&z);
        for (first, last) in [(0, z.len() - 1), (3, 200), (17, 18), (100, 100), (250, 383)] {
            for threshold in [-0.2_f32, 0.05, 0.3] {
                let initial: Vec<i8> = (0..z.len())
                    .map(|index| if index % 11 == 0 { 4 } else { 0 })
                    .collect();
                let mut expected = initial.clone();
                let mut reference = noise.prepare_column_3d(x, y);
                noise.mark_column_3d_descending_with(
                    &mut reference,
                    &bounds,
                    &z[first..=last],
                    threshold,
                    1,
                    &mut expected[first..=last],
                );
                let mut actual = initial;
                let mut column = noise.prepare_column_3d(x, y);
                noise.mark_column_3d_range_descending(
                    &mut column,
                    &bounds,
                    &z,
                    &starts,
                    first..=last,
                    threshold,
                    1,
                    &mut actual,
                );
                assert_eq!(
                    actual, expected,
                    "range {first}..={last} threshold {threshold}"
                );
            }
        }
    }

    #[test]
    fn column_marking_skips_marked_positions_and_scans_downwards() {
        let noise = PerlinNoise::new(17);
        let x = PerlinNoise::prepare_axis_3d(-23.5 / 4.099);
        let y = PerlinNoise::prepare_axis_3d(12.125 / 4.099);
        let z: Vec<_> = (-64..320)
            .map(|level| PerlinNoise::prepare_axis_3d(f64::from(level as f32 / 16.411_f32)))
            .collect();
        let mut marks: Vec<i8> = (0..z.len())
            .map(|index| if index % 7 == 0 { 9 } else { 0 })
            .collect();
        let mut expected = marks.clone();
        let mut reference = noise.prepare_column_3d(x, y);
        for index in (0..z.len()).rev() {
            if expected[index] == 0 {
                if noise.get_perlin_noise_3d_column_prepared(&mut reference, z[index]) >= 0.05 {
                    expected[index] = 2;
                }
            }
        }
        let mut column = noise.prepare_column_3d(x, y);
        assert!(
            noise.mark_column_3d_descending(&mut column, &z, 0.05, 2, &mut marks) <= z.len() as u64
        );
        assert_eq!(marks, expected);
        assert!(marks.contains(&2) && marks.contains(&0));
    }

    #[test]
    fn cell_estimates_stay_far_inside_the_decision_margin() {
        // A threshold decision is taken from the estimate alone when it clears the
        // threshold by CELL_BOUND_MARGIN, so its error must stay well below that
        let mut largest = 0.0_f32;
        for seed in [-0x1234_5678, 0, 0x3141_5926, i64::MAX - 3] {
            let noise = PerlinNoise::new(seed);
            for column in 0..200 {
                let x = PerlinNoise::prepare_axis_3d(f64::from(column * 37 - 3000) / 4.099);
                let y = PerlinNoise::prepare_axis_3d(f64::from(column * 53 + 17) / 16.411);
                let mut prepared = noise.prepare_column_3d(x, y);
                let bounds = CellBounds::new(x, y);
                for level in -64..320 {
                    let z = PerlinNoise::prepare_axis_3d(f64::from(level as f32 / 4.099_f32));
                    let exact = noise.fast.sample_3d_column_prepared(&mut prepared, z);
                    let estimate = bounds.lines(prepared.gradients).estimate(z);
                    largest = largest.max((estimate - exact).abs());
                }
            }
        }
        assert!(
            f64::from(largest) * 100.0 < CELL_BOUND_MARGIN,
            "largest estimate error {largest}"
        );
    }

    #[test]
    fn skipped_cells_never_change_a_decision() {
        let z: Vec<_> = (-64..320)
            .map(|level| PerlinNoise::prepare_axis_3d(f64::from(level as f32 / 4.099_f32)))
            .collect();
        let (mut sampled, mut possible) = (0, 0);
        for seed in [-0x1234_5678, 0, 0x3141_5926] {
            let noise = PerlinNoise::new(seed);
            for column in 0..64 {
                let x = PerlinNoise::prepare_axis_3d(f64::from(column * 37 - 1000) / 4.099);
                let y = PerlinNoise::prepare_axis_3d(f64::from(column * 53 + 17) / 4.099);
                for threshold in [-0.2_f32, 0.0, 0.1, 0.2, 0.25, 0.3, 0.35, 0.4, 0.45] {
                    let mut reference = noise.prepare_column_3d(x, y);
                    let expected: Vec<i8> = z
                        .iter()
                        .rev()
                        .map(|&axis| {
                            i8::from(
                                noise.get_perlin_noise_3d_column_prepared(&mut reference, axis)
                                    >= threshold,
                            )
                        })
                        .rev()
                        .collect();
                    let mut marks = vec![0_i8; z.len()];
                    let mut column = noise.prepare_column_3d(x, y);
                    sampled +=
                        noise.mark_column_3d_descending(&mut column, &z, threshold, 1, &mut marks);
                    possible += z.len() as u64;
                    assert_eq!(
                        marks, expected,
                        "seed {seed} column {column:?} threshold {threshold}"
                    );
                }
            }
        }
        assert!(
            sampled * 10 < possible * 6,
            "only {} of {possible} samples were skipped",
            possible - sampled
        );
    }

    #[test]
    fn column_marking_is_exact_across_partial_cells_and_the_lattice_wrap() {
        // Vertical cells 244 to 268, so the scan crosses the period of the permutation
        let z: Vec<_> = (1000..1100)
            .map(|level| PerlinNoise::prepare_axis_3d(f64::from(level as f32 / 4.099_f32)))
            .collect();
        for seed in [-0x1234_5678, 0, 0x3141_5926] {
            let noise = PerlinNoise::new(seed);
            for column in 0..32 {
                let x = PerlinNoise::prepare_axis_3d(f64::from(column * 41 + 3) / 4.099);
                let y = PerlinNoise::prepare_axis_3d(f64::from(column * 29 - 500) / 4.099);
                for threshold in [0.0_f32, 0.2, 0.3, 0.4] {
                    // A slice that starts and ends inside a cell, with some positions taken
                    let range = 5..90;
                    let initial: Vec<i8> = range
                        .clone()
                        .map(|index| if index % 7 == 0 { 2 } else { 0 })
                        .collect();
                    let mut reference = noise.prepare_column_3d(x, y);
                    let expected: Vec<i8> = range
                        .clone()
                        .zip(&initial)
                        .map(|(index, &taken)| {
                            let value =
                                noise.get_perlin_noise_3d_column_prepared(&mut reference, z[index]);
                            if taken != 0 {
                                taken
                            } else {
                                i8::from(value >= threshold)
                            }
                        })
                        .collect();
                    let mut marks = initial.clone();
                    let mut prepared = noise.prepare_column_3d(x, y);
                    let bounds = PerlinColumnBounds::new(x, y);
                    noise.mark_column_3d_descending_with(
                        &mut prepared,
                        &bounds,
                        &z[range],
                        threshold,
                        1,
                        &mut marks,
                    );
                    assert_eq!(
                        marks, expected,
                        "seed {seed} column {column} threshold {threshold}"
                    );
                }
            }
        }
    }

    #[test]
    fn prepared_3d_axes_match_scalar_noise_bit_for_bit() {
        for seed in [-0x1234_5678, 0, 0x3141_5926] {
            let noise = PerlinNoise::new(seed);
            for x in [-131_073.25, -16.411, -0.125, 0.0, 19.875, 131_072.5] {
                for y in [-257.75, -4.099, 0.0, 13.25, 4097.125] {
                    for z in [-64.5, -1.0, 0.0, 62.25, 255.875] {
                        let prepared = noise.get_perlin_noise_3d_prepared(
                            PerlinNoise::prepare_axis_3d(x),
                            PerlinNoise::prepare_axis_3d(y),
                            PerlinNoise::prepare_axis_3d(z),
                        );
                        assert_eq!(
                            prepared.to_bits(),
                            noise.get_perlin_noise_3d(x, y, z).to_bits(),
                            "seed={seed} x={x} y={y} z={z}"
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn java_noise_golden_is_bit_exact() {
        let mut perlin = HashMap::<i64, PerlinNoise>::new();
        let mut fields = HashMap::<(i64, usize, u64), RandomField>::new();
        let mut checked = 0usize;
        for (line_index, raw) in include_str!("../../../golden/perlin-golden.txt")
            .lines()
            .enumerate()
        {
            let line = raw.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let t: Vec<_> = line.split_whitespace().collect();
            let kind = t[0];
            let seed: i64 = t[1].parse().unwrap();
            let value_token = t.last().unwrap();
            let expected = if value_token.starts_with("EX:") {
                0
            } else {
                u32::from_str_radix(value_token.trim_start_matches("0x"), 16).unwrap()
            };
            let noise = perlin.entry(seed).or_insert_with(|| PerlinNoise::new(seed));
            let actual = match kind {
                "perlin1d" | "fastperlin1d" => {
                    assert_eq!(t.len(), 4);
                    let x: f64 = t[2].parse().unwrap();
                    if kind == "perlin1d" {
                        noise.get_perlin_noise_1d(x)
                    } else {
                        noise.sample_fast_1d(x)
                    }
                }
                "perlin2d" | "fastperlin2d" => {
                    assert_eq!(t.len(), 5);
                    let (x, y): (f64, f64) = (t[2].parse().unwrap(), t[3].parse().unwrap());
                    if kind == "perlin2d" {
                        noise.get_perlin_noise_2d(x, y)
                    } else {
                        noise.sample_fast_2d(x, y)
                    }
                }
                "perlin3d" | "fastperlin3d" => {
                    assert_eq!(t.len(), 6);
                    let (x, y, z): (f64, f64, f64) = (
                        t[2].parse().unwrap(),
                        t[3].parse().unwrap(),
                        t[4].parse().unwrap(),
                    );
                    if kind == "perlin3d" {
                        noise.get_perlin_noise_3d(x, y, z)
                    } else {
                        noise.sample_fast_3d(x, y, z)
                    }
                }
                "promillage" => {
                    assert_eq!(t.len(), 4);
                    let p: f32 = t[2].parse().unwrap();
                    if t[3].starts_with("EX:") {
                        assert!(
                            std::panic::catch_unwind(|| get_level_for_promillage(p)).is_err(),
                            "line {}: expected an out-of-range panic",
                            line_index + 1
                        );
                        checked += 1;
                        continue;
                    }
                    get_level_for_promillage(p)
                }
                "randomfield2d" | "randomfield3d" => {
                    let is_3d = kind.ends_with("3d");
                    assert_eq!(t.len(), if is_3d { 8 } else { 7 });
                    let bits: usize = t[2].parse().unwrap();
                    let scale: f64 = t[3].parse().unwrap();
                    let field = fields
                        .entry((seed, bits, scale.to_bits()))
                        .or_insert_with(|| RandomField::new(bits, scale, seed));
                    let x: i32 = t[4].parse().unwrap();
                    let y: i32 = t[5].parse().unwrap();
                    let value = if is_3d {
                        field.get_value_3d(x, y, t[6].parse().unwrap())
                    } else {
                        field.get_value_2d(x, y)
                    };
                    assert_eq!(value as u32, expected, "line {}: {line}", line_index + 1);
                    checked += 1;
                    continue;
                }
                _ => panic!("line {}: unknown noise golden kind {kind}", line_index + 1),
            };
            assert_eq!(
                actual.to_bits(),
                expected,
                "line {}: {line}",
                line_index + 1
            );
            checked += 1;
        }
        assert!(checked > 1000, "only verified {checked} noise samples");
    }
}
