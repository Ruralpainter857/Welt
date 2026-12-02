//! Integer-half-coordinate rasterisation used by the isometric tile renderer.
//! Pixels use Java2D's straight ARGB source-over arithmetic, including its
//! separate source-alpha and antialias coverage multiplication.

pub const MAX_BYTES: usize = 32 * 1024 * 1024;
const AREA: usize = 128 * 128;
const HEADER: usize = 64;
const RECORD: usize = 32;

fn int(data: &[u8], at: usize) -> i32 {
    i32::from_le_bytes(data[at..at + 4].try_into().unwrap())
}

/// WI3D version 1. All offsets, column spans and the complete output are checked
/// before pixels are touched, allowing the caller to fall back to Java.
pub fn render(data: &mut [u8]) -> Result<(), &'static str> {
    let bad = "invalid isometric frame";
    if data.len() < HEADER + AREA * RECORD
        || data.len() > MAX_BYTES
        || !cfg!(target_endian = "little")
    {
        return Err(bad);
    }
    let height = int(data, 16);
    let rotation = int(data, 20);
    let minimum = int(data, 24);
    let maximum = int(data, 28);
    let output = int(data, 52) as usize;
    let tops = HEADER + AREA * RECORD;
    let colours = int(data, 56) as usize;
    if int(data, 0) != 0x44334957
        || int(data, 4) != 1
        || int(data, 8) != AREA as i32
        || int(data, 12) != 256
        || !(0..=3).contains(&rotation)
        || !(128..=8192).contains(&height)
        || minimum < -1_000_000
        || maximum > 1_000_000
        || maximum < minimum
        || maximum - minimum + 128 != height
        || int(data, 48) != HEADER as i32
        || int(data, 60) != 0
        || colours > 2_097_152
        || output != tops + colours * 4
        || output + 256 * height as usize * 4 != data.len()
    {
        return Err(bad);
    }
    for cell in 0..AREA {
        let at = HEADER + cell * RECORD;
        let terrain = int(data, at);
        let fluid = int(data, at + 4);
        let subsurface = int(data, at + 8);
        let flags = int(data, at + 12);
        let offset = int(data, at + 16) as usize;
        if !(0..=15).contains(&flags) || int(data, at + 28) != 0 {
            return Err(bad);
        }
        if flags & 1 == 0 {
            continue;
        }
        if terrain < minimum
            || terrain > maximum
            || fluid < minimum
            || fluid > maximum
            || subsurface < -8192
            || subsurface > maximum - minimum
        {
            return Err(bad);
        }
        let count = (terrain - minimum - subsurface - 1).max(0) as usize;
        if flags & 8 == 0
            && (offset < tops
                || offset > output
                || count > (output - offset) / 4
                || !offset.is_multiple_of(4))
        {
            return Err(bad);
        }
    }
    let stone = int(data, 32) as u32;
    let water = int(data, 36) as u32;
    let lava = int(data, 40) as u32;
    let ice = int(data, 44) as u32;
    let (inputs, pixels) = data.split_at_mut(output);
    // JNI direct storage is aligned; refuse other callers without writing anything.
    let (prefix, words, suffix) = unsafe { pixels.align_to_mut::<u32>() };
    if !prefix.is_empty() || !suffix.is_empty() {
        return Err(bad);
    }
    words.fill(0);
    let colours = Colours {
        stone,
        water,
        lava,
        ice,
    };
    COVERS.with(|covers| {
        let mut covers = covers.borrow_mut();
        covers.clear();
        covers.resize(words.len(), 0);
        let mut raster = Raster {
            pixels: words,
            width: 256,
            height: height as usize,
            covers: &mut covers,
            pass: Pass::Mark,
            draw: 0,
        };
        // Most of what is drawn is hidden by the columns drawn after it: find, for each
        // pixel, the last draw that covers it completely, then paint only from there on.
        // A complete opaque draw replaces the pixel whatever it held, so the result is
        // the same as painting every draw.
        draw(&mut raster, inputs, rotation, minimum, maximum, colours);
        raster.pass = Pass::Paint;
        raster.draw = 0;
        draw(&mut raster, inputs, rotation, minimum, maximum, colours);
    });
    Ok(())
}

thread_local! {
    static COVERS: std::cell::RefCell<Vec<u32>> = const { std::cell::RefCell::new(Vec::new()) };
}

/// The colours of the stone below the top layer and of the fluids.
#[derive(Clone, Copy)]
struct Colours {
    stone: u32,
    water: u32,
    lava: u32,
    ice: u32,
}

/// Draw the columns of a validated frame, back to front.
fn draw(
    raster: &mut Raster,
    inputs: &[u8],
    rotation: i32,
    minimum: i32,
    maximum: i32,
    colours: Colours,
) {
    let Colours {
        stone,
        water,
        lava,
        ice,
    } = colours;
    for x in 0..128 {
        for y in 0..128 {
            let (tx, ty) = match rotation {
                0 => (x, y),
                1 => (y, 127 - x),
                2 => (127 - x, 127 - y),
                _ => (127 - y, x),
            };
            let at = HEADER + (tx + ty * 128) as usize * RECORD;
            let flags = int(inputs, at + 12);
            if flags & 1 == 0 {
                continue;
            }
            let terrain = int(inputs, at);
            let fluid = int(inputs, at + 4);
            let subsurface = int(inputs, at + 8);
            let ix = 127 + x - y;
            let iy = x + y + 2 * (maximum - minimum) + 1;
            raster.rectangle(ix, iy - 2 * subsurface, subsurface, stone);
            let count = (terrain - minimum - subsurface - 1).max(0);
            if flags & 8 != 0 {
                raster.rectangle(
                    ix,
                    iy - 2 * (terrain - minimum) + 2,
                    count,
                    int(inputs, at + 24) as u32,
                );
            } else {
                let offset = int(inputs, at + 16) as usize;
                for z in 0..count {
                    raster.line(
                        ix,
                        iy - 2 * (subsurface + 1 + z),
                        int(inputs, offset + z as usize * 4) as u32,
                        255,
                    );
                }
            }
            raster.line(
                ix,
                iy - 2 * (terrain - minimum),
                int(inputs, at + 20) as u32,
                255,
            );
            if fluid > terrain {
                for z in terrain + 1..=fluid {
                    let frozen = z == fluid && flags & 4 != 0;
                    raster.line(
                        ix,
                        iy - 2 * (z - minimum),
                        if frozen {
                            ice
                        } else if flags & 2 != 0 {
                            lava
                        } else {
                            water
                        },
                        if frozen { 255 } else { 96 },
                    );
                }
            }
        }
    }
}

fn mul(a: u32, b: u32) -> u32 {
    (a * b + 127) / 255
}

/// The 24-bit reciprocals of the alphas, as OpenJDK 17 AlphaMath.c computes them, including its rounding at
/// ties; exact integer division rounds some channels differently.
/// https://github.com/openjdk/jdk17u/blob/master/src/java.desktop/share/native/libawt/java2d/loops/AlphaMath.c
const RECIPROCALS: [u64; 256] = {
    let mut reciprocals = [0_u64; 256];
    let mut alpha = 1;
    while alpha < 256 {
        reciprocals[alpha] = ((255_u64 << 24) + (alpha as u64 / 2)) / alpha as u64;
        alpha += 1;
    }
    reciprocals
};

#[cfg(test)]
fn blend(destination: u32, colour: u32, alpha: u32, coverage: u32) -> u32 {
    Source::new(colour, alpha, coverage).over(destination)
}

/// A colour drawn with an alpha and an antialias coverage, with the part of the
/// blending that does not depend on the pixels it is drawn over.
#[derive(Clone, Copy)]
struct Source {
    /// The colour itself, with an opaque alpha, if it replaces whatever it is drawn over.
    replacement: Option<u32>,
    source_alpha: u32,
    remainder: u32,
    /// The colour channels multiplied by the alpha and the coverage, blue first.
    channels: [u32; 3],
}

impl Source {
    fn new(colour: u32, alpha: u32, coverage: u32) -> Self {
        let source_alpha = mul(alpha, coverage);
        Self {
            replacement: (alpha == 255 && coverage == 255)
                .then_some(0xff000000 | (colour & 0xffffff)),
            source_alpha,
            remainder: 255 - source_alpha,
            channels: [0, 8, 16].map(|shift| mul(mul((colour >> shift) & 255, alpha), coverage)),
        }
    }

    /// The colour drawn over `destination`.
    fn over(&self, destination: u32) -> u32 {
        if let Some(replacement) = self.replacement {
            return replacement;
        }
        let destination_alpha = destination >> 24;
        if destination_alpha == 255 {
            // The general case below with an opaque destination: its factor is the
            // remainder itself, the result is opaque, and the reciprocal of 255 is
            // exactly 1 << 24, so each channel is the plain sum
            let mut result = 0xff000000;
            for (channel, shift) in self.channels.into_iter().zip([0, 8, 16]) {
                let previous = mul((destination >> shift) & 255, self.remainder);
                result |= (channel + previous).min(255) << shift;
            }
            return result;
        }
        let destination_factor = mul(destination_alpha, self.remainder);
        let result_alpha = self.source_alpha + destination_factor;
        if result_alpha == 0 {
            return 0;
        }
        let mut result = result_alpha << 24;
        let reciprocal = RECIPROCALS[result_alpha as usize];
        for (channel, shift) in self.channels.into_iter().zip([0, 8, 16]) {
            let previous = mul((destination >> shift) & 255, destination_factor);
            let value = (((1_u64 << 23) + u64::from(channel + previous) * reciprocal) >> 24) as u32;
            result |= value.min(255) << shift;
        }
        result
    }
}

/// What a pass over the draws of a frame does with them.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Pass {
    /// Record in the covers the last draw that covers each pixel completely and opaquely.
    Mark,
    /// Paint the draws from the one recorded for each pixel on.
    Paint,
}

struct Raster<'a> {
    pixels: &'a mut [u32],
    width: usize,
    height: usize,
    /// For each pixel, the number of the last draw that covers it completely and
    /// opaquely, or 0; empty to paint every draw.
    covers: &'a mut [u32],
    pass: Pass,
    /// The number of the current draw, counted from 1 in each pass.
    draw: u32,
}

impl Raster<'_> {
    fn pixel(&mut self, x: i32, y: i32, source: &Source) {
        if x < 0 || y < 0 || x as usize >= self.width || y as usize >= self.height {
            return;
        }
        let index = x as usize + y as usize * self.width;
        match self.pass {
            Pass::Mark => {
                if source.replacement.is_some() {
                    self.covers[index] = self.draw;
                }
            }
            Pass::Paint => {
                if self.covers.is_empty() || self.draw >= self.covers[index] {
                    self.pixels[index] = source.over(self.pixels[index]);
                }
            }
        }
    }

    /// A unit-width square-capped horizontal line from (x+.5,y/2) to (x+1.5,y/2).
    fn line(&mut self, x: i32, doubled_y: i32, colour: u32, alpha: u32) {
        self.draw += 1;
        let row = doubled_y.div_euclid(2);
        if self.pass == Pass::Mark && (alpha != 255 || doubled_y & 1 == 0) {
            // Translucent or straddling two rows, it covers no pixel completely
            return;
        }
        if doubled_y & 1 != 0 {
            let source = Source::new(colour, alpha, 255);
            for column in x..x + 2 {
                self.pixel(column, row, &source);
            }
        } else {
            let source = Source::new(colour, alpha, 127);
            for column in x..x + 2 {
                self.pixel(column, row - 1, &source);
                self.pixel(column, row, &source);
            }
        }
    }

    /// An opaque rectangle from (x+.5,y/2), width two and integral height.
    fn rectangle(&mut self, x: i32, doubled_y: i32, height: i32, colour: u32) {
        if height <= 0 {
            return;
        }
        self.draw += 1;
        let first = doubled_y.div_euclid(2);
        let half = doubled_y & 1 != 0;
        let end = first + height + i32::from(half);
        let (top, bottom) = (first.max(0), end.min(self.height as i32));
        if top >= bottom {
            return;
        }
        // A half coordinate leaves the first and the last row half covered, and the
        // outer columns are always half covered
        let half_row = |row: i32| half && (row == first || row == end - 1);
        let (draw, width) = (self.draw, self.width);
        let rows = top as usize..bottom as usize;
        match self.pass {
            Pass::Mark => {
                // Only the middle of the rectangle covers whole pixels
                if !(0..width as i32).contains(&(x + 1)) {
                    return;
                }
                let column = (x + 1) as usize;
                for row in rows {
                    if !half_row(row as i32) {
                        self.covers[column + row * width] = draw;
                    }
                }
            }
            Pass::Paint => {
                for (offset, horizontal) in [127, 255, 127].into_iter().enumerate() {
                    let column = x + offset as i32;
                    if !(0..width as i32).contains(&column) {
                        continue;
                    }
                    let column = column as usize;
                    let full = Source::new(colour, 255, horizontal);
                    let partial = Source::new(colour, 255, mul(127, horizontal));
                    for row in rows.clone() {
                        let index = column + row * width;
                        if self.covers.is_empty() || draw >= self.covers[index] {
                            let source = if half_row(row as i32) {
                                &partial
                            } else {
                                &full
                            };
                            self.pixels[index] = source.over(self.pixels[index]);
                        }
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn single_draw_matches_java2d_half_coordinate_samples() {
        assert_eq!(blend(0, 0x123456, 255, 127), 0x7f123456);
        assert_eq!(blend(0, 0x123456, 255, 63), 0x3f103555);
        assert_eq!(blend(0, 0x123456, 96, 255), 0x60133555);
        assert_eq!(blend(0, 0x123456, 96, 127), 0x30103555);
        // Java2D oracle, seed 197, TYPE_INT_ARGB, arbitrary straight-alpha destinations.
        for (destination, colour, alpha, coverage, expected) in [
            (0x25b0d2ae, 0x655aab, 96, 63, 0x3a8d9eab),
            (0xd20934f3, 0x2fe612, 96, 63, 0xd60d47da),
            (0x8a11d3c5, 0x725d2a, 255, 63, 0xa735a689),
            (0x3729b85c, 0x42be49, 96, 255, 0x823bbe4c),
            (0xc640636a, 0xb9bc72, 96, 63, 0xcb4e6d6b),
            (0x92e13c9f, 0x7a5e1d, 255, 127, 0xc89f524c),
        ] {
            assert_eq!(blend(destination, colour, alpha, coverage), expected);
        }
    }
    #[test]
    fn half_coordinate_line_is_square_capped_and_clipped() {
        let mut pixels = [0; 9];
        Raster {
            pixels: &mut pixels,
            width: 3,
            height: 3,
            covers: &mut [],
            pass: Pass::Paint,
            draw: 0,
        }
        .line(-1, 3, 0x123456, 255);
        assert_eq!(pixels, [0, 0, 0, 0xff123456, 0, 0, 0, 0, 0]);
    }

    #[test]
    fn skipping_covered_draws_leaves_the_same_pixels() {
        let mut state = 197_u32;
        let mut next = move |bound: u32| {
            state = state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (state >> 8) % bound
        };
        // Overlapping opaque and translucent lines and rectangles, partly off the raster
        let draws: Vec<_> = (0..3000)
            .map(|_| {
                (
                    next(3) == 0,
                    next(40) as i32 - 4,
                    next(100) as i32 - 8,
                    next(24) as i32,
                    next(1 << 24),
                    if next(3) == 0 { 96 } else { 255 },
                )
            })
            .collect();
        let paint = |two_passes: bool| {
            let (mut pixels, mut covers) = (vec![0; 32 * 48], vec![0; 32 * 48]);
            let mut raster = Raster {
                pixels: &mut pixels,
                width: 32,
                height: 48,
                covers: if two_passes { &mut covers } else { &mut [] },
                pass: if two_passes { Pass::Mark } else { Pass::Paint },
                draw: 0,
            };
            for pass in if two_passes { 0..2 } else { 1..2 } {
                if pass == 1 {
                    raster.pass = Pass::Paint;
                    raster.draw = 0;
                }
                for &(rectangle, x, doubled_y, height, colour, alpha) in &draws {
                    if rectangle {
                        raster.rectangle(x, doubled_y, height, colour);
                    } else {
                        raster.line(x, doubled_y, colour, alpha);
                    }
                }
            }
            pixels
        };
        assert_eq!(paint(true), paint(false));
    }

    fn empty_frame() -> Vec<u8> {
        let output = HEADER + AREA * RECORD;
        let mut frame = vec![0; output + 256 * 128 * 4];
        for (at, value) in [
            (0, 0x44334957),
            (4, 1),
            (8, AREA as i32),
            (12, 256),
            (16, 128),
            (48, HEADER as i32),
            (52, output as i32),
        ] {
            frame[at..at + 4].copy_from_slice(&value.to_le_bytes());
        }
        frame[output..].fill(0xa5);
        frame
    }

    #[test]
    fn invalid_frames_leave_inputs_and_pixels_untouched() {
        for (at, value) in [
            (0, 0),
            (4, 2),
            (16, -1),
            (20, 4),
            (52, -1),
            (56, i32::MAX),
            (60, 1),
            (HEADER + 12, 16),
        ] {
            let mut frame = empty_frame();
            frame[at..at + 4].copy_from_slice(&value.to_le_bytes());
            let before = frame.clone();
            assert!(render(&mut frame).is_err());
            assert_eq!(frame, before);
        }
        let mut frame = empty_frame();
        frame[HEADER + 12..HEADER + 16].copy_from_slice(&1_i32.to_le_bytes());
        let before = frame.clone();
        assert!(render(&mut frame).is_err());
        assert_eq!(frame, before);
    }

    #[test]
    fn empty_columns_produce_a_complete_transparent_image() {
        let mut frame = empty_frame();
        let output = int(&frame, 52) as usize;
        let input = frame[..output].to_vec();
        render(&mut frame).unwrap();
        assert_eq!(frame[..output], input);
        assert!(frame[output..].iter().all(|&value| value == 0));
    }
}
