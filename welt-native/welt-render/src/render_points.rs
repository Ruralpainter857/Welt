//! The points a zoomed out view samples from a tile, read straight from the planes the tile keeps in native memory.
//!
//! For every displayed point the terrain of its cell is taken, and the rounded height and the water level (if above
//! the height) of the cell and of the cells above, left of, right of and below it, in that order. Neighbours outside
//! the tile get the default water level as height and no water. This is what `Tile.copySampledRenderPoints` assembles
//! in Java, and the results are identical.

use crate::viewport::java_round;

/// Cells per tile plane.
pub const AREA: usize = 16384;
/// The height given to a neighbour outside the tile.
const DEFAULT_WATER_LEVEL: i32 = 62;
/// The water level of a cell without water above its surface.
const DRY: i32 = i32::MIN;
const NEIGHBOUR_X: [i32; 5] = [0, 0, -1, 1, 0];
const NEIGHBOUR_Y: [i32; 5] = [0, -1, 0, 0, 1];

/// The heights of a tile, in 1/256ths of a block above its lowest height.
#[derive(Clone, Copy)]
pub enum Heights<'a> {
    Tall(&'a [i32]),
    Low(&'a [u16]),
}

/// The water levels of a tile, in blocks above its lowest height.
#[derive(Clone, Copy)]
pub enum Water<'a> {
    Tall(&'a [u16]),
    Low(&'a [u8]),
}

/// Sample every `1 << shift`th cell of each row and column. `terrains` receives one terrain per point, `heights` and
/// `wets` five values per point. Returns false if the shift or the sizes do not fit.
#[allow(clippy::too_many_arguments)]
pub fn sample(
    terrain: &[u8],
    heights: Heights,
    water: Water,
    min_height: i32,
    shift: u32,
    terrains: &mut [u8],
    heights_out: &mut [i32],
    wets: &mut [i32],
) -> bool {
    if !(1..=7).contains(&shift) {
        return false;
    }
    let width = 128usize >> shift;
    let area = width * width;
    let planes_fit = terrain.len() >= AREA
        && match heights {
            Heights::Tall(cells) => cells.len() >= AREA,
            Heights::Low(cells) => cells.len() >= AREA,
        }
        && match water {
            Water::Tall(cells) => cells.len() >= AREA,
            Water::Low(cells) => cells.len() >= AREA,
        };
    if !planes_fit || terrains.len() < area || heights_out.len() < area * 5 || wets.len() < area * 5
    {
        return false;
    }
    // Rounded as Tile.roundedRenderHeight() does, with its test for the integer shortcut taken once
    let integer_rounding = min_height > -32768 && min_height < 32768;
    let height_at = |cell: usize| -> i32 {
        match heights {
            Heights::Tall(cells) => {
                let raw = cells[cell];
                if integer_rounding && (0..(1 << 23)).contains(&raw) {
                    min_height + ((raw + 128) >> 8)
                } else {
                    java_round(raw as f32 / 256.0 + min_height as f32)
                }
            }
            Heights::Low(cells) => {
                let raw = i32::from(cells[cell]);
                if integer_rounding {
                    min_height + ((raw + 128) >> 8)
                } else {
                    java_round(raw as f32 / 256.0 + min_height as f32)
                }
            }
        }
    };
    let water_at = |cell: usize| -> i32 {
        match water {
            Water::Tall(cells) => i32::from(cells[cell]) + min_height,
            Water::Low(cells) => i32::from(cells[cell]) + min_height,
        }
    };
    for row in 0..width {
        let y = (row << shift) as i32;
        for col in 0..width {
            let x = (col << shift) as i32;
            let point = col + row * width;
            terrains[point] = terrain[(x | (y << 7)) as usize];
            for neighbour in 0..5 {
                let nx = x + NEIGHBOUR_X[neighbour];
                let ny = y + NEIGHBOUR_Y[neighbour];
                let (height, wet) = if (nx | ny) & !127 == 0 {
                    let cell = (nx | (ny << 7)) as usize;
                    let height = height_at(cell);
                    let level = water_at(cell);
                    (height, if level > height { level } else { DRY })
                } else {
                    (DEFAULT_WATER_LEVEL, DRY)
                };
                heights_out[point * 5 + neighbour] = height;
                wets[point * 5 + neighbour] = wet;
            }
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The Java loop, transcribed literally.
    fn reference(
        terrain: &[u8],
        heights: Heights,
        water: Water,
        min_height: i32,
        shift: u32,
    ) -> (Vec<u8>, Vec<i32>, Vec<i32>) {
        let width = 128usize >> shift;
        let area = width * width;
        let (mut t, mut h, mut w) = (vec![0u8; area], vec![0i32; area * 5], vec![0i32; area * 5]);
        let integer = min_height > -32768 && min_height < 32768;
        for row in 0..width {
            for col in 0..width {
                let (x, y) = ((col << shift) as i32, (row << shift) as i32);
                t[col + row * width] = terrain[(x | (y << 7)) as usize];
                for n in 0..5 {
                    let (nx, ny) = (x + NEIGHBOUR_X[n], y + NEIGHBOUR_Y[n]);
                    let mut height = 62;
                    let mut wet = i32::MIN;
                    if (0..128).contains(&nx) && (0..128).contains(&ny) {
                        let cell = (nx + ny * 128) as usize;
                        let level;
                        match (heights, water) {
                            (Heights::Tall(hs), Water::Tall(ws)) => {
                                let raw = hs[cell];
                                height = if integer && raw >= 0 && raw < (1 << 23) {
                                    min_height + ((raw + 128) >> 8)
                                } else {
                                    (f64::from(raw as f32 / 256.0 + min_height as f32) + 0.5)
                                        .floor() as i32
                                };
                                level = i32::from(ws[cell]) + min_height;
                            }
                            (Heights::Low(hs), Water::Low(ws)) => {
                                let raw = i32::from(hs[cell]);
                                height = if integer {
                                    min_height + ((raw + 128) >> 8)
                                } else {
                                    (f64::from(raw as f32 / 256.0 + min_height as f32) + 0.5)
                                        .floor() as i32
                                };
                                level = i32::from(ws[cell]) + min_height;
                            }
                            _ => unreachable!(),
                        }
                        if level > height {
                            wet = level;
                        }
                    }
                    h[(col + row * width) * 5 + n] = height;
                    w[(col + row * width) * 5 + n] = wet;
                }
            }
        }
        (t, h, w)
    }

    fn noise(seed: &mut u64) -> u64 {
        *seed ^= *seed << 13;
        *seed ^= *seed >> 7;
        *seed ^= *seed << 17;
        *seed
    }

    #[test]
    fn matches_the_java_sampling_of_tall_and_low_tiles() {
        let mut seed = 0x9e37_79b9_7f4a_7c15;
        let terrain: Vec<u8> = (0..AREA).map(|_| noise(&mut seed) as u8).collect();
        let tall: Vec<i32> = (0..AREA)
            .map(|i| {
                if i % 97 == 0 {
                    -5
                } else {
                    (noise(&mut seed) % (400 << 8)) as i32
                }
            })
            .collect();
        let tall_water: Vec<u16> = (0..AREA).map(|_| (noise(&mut seed) % 400) as u16).collect();
        let low: Vec<u16> = (0..AREA).map(|_| noise(&mut seed) as u16).collect();
        let low_water: Vec<u8> = (0..AREA).map(|_| noise(&mut seed) as u8).collect();
        for shift in 1..=7 {
            let width = 128usize >> shift;
            let area = width * width;
            for (heights, water, min_heights) in [
                (
                    Heights::Tall(&tall),
                    Water::Tall(&tall_water),
                    [-64, 0, 40000],
                ),
                (Heights::Low(&low), Water::Low(&low_water), [0, -64, -70000]),
            ] {
                for min_height in min_heights {
                    let (mut t, mut h, mut w) =
                        (vec![0u8; area], vec![0i32; area * 5], vec![0i32; area * 5]);
                    assert!(sample(
                        &terrain, heights, water, min_height, shift, &mut t, &mut h, &mut w
                    ));
                    let (et, eh, ew) = reference(&terrain, heights, water, min_height, shift);
                    assert_eq!(
                        (t, h, w),
                        (et, eh, ew),
                        "shift {shift} min height {min_height}"
                    );
                }
            }
        }
    }

    #[test]
    fn refuses_shifts_and_sizes_that_do_not_fit() {
        let terrain = vec![0u8; AREA];
        let heights = vec![0u16; AREA];
        let water = vec![0u8; AREA];
        let (mut t, mut h, mut w) = (vec![0u8; 4096], vec![0i32; 4096 * 5], vec![0i32; 4096 * 5]);
        for shift in [0, 8] {
            assert!(!sample(
                &terrain,
                Heights::Low(&heights),
                Water::Low(&water),
                0,
                shift,
                &mut t,
                &mut h,
                &mut w
            ));
        }
        assert!(!sample(
            &terrain[..100],
            Heights::Low(&heights),
            Water::Low(&water),
            0,
            1,
            &mut t,
            &mut h,
            &mut w
        ));
        assert!(!sample(
            &terrain,
            Heights::Low(&heights),
            Water::Low(&water),
            0,
            1,
            &mut t[..10],
            &mut h,
            &mut w
        ));
    }
}
