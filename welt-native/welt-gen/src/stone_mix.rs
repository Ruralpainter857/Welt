//! The materials of the Java `Terrain.STONE_MIX` for whole columns of blocks.
//!
//! The terrain takes granite, diorite or andesite where the noise of that
//! material, tried in that order, exceeds its chance, and stone elsewhere.
//! Below zero the mix fades to tuff and deepslate over at most four blocks,
//! by a depth drawn from the position. Only the decisions are made here; Java
//! maps them to its materials and writes the blocks.

use std::cell::RefCell;
use welt_core::noise::perlin::{PerlinAxis3D, PerlinColumnBounds};
use welt_core::noise::PerlinNoise;

/// Stone, or deepslate below the fade.
pub const STONE: u8 = 0;
/// Granite, or tuff below the fade.
pub const GRANITE: u8 = 1;
/// Diorite, or deepslate along the x axis below the fade.
pub const DIORITE: u8 = 2;
/// Andesite, or deepslate along the z axis below the fade.
pub const ANDESITE: u8 = 3;
/// Added to the material of a block below the fade.
pub const DEEP: u8 = 4;

/// The longest column that can be filled at once.
pub const MAX_COLUMN: usize = 4096;

/// The settings of the terrain for one world.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct StoneMixSettings {
    /// The seed of the world, from which the fade depth is drawn.
    pub seed: i64,
    /// The seeds of the granite, diorite and andesite noises.
    pub noise_seeds: [i64; 3],
    /// The levels the granite, diorite and andesite noises must exceed.
    pub chances: [f32; 3],
    /// The size of the blobs: block coordinates are divided by it, in single
    /// precision, before sampling the noises.
    pub blob_size: f32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidColumn;

struct Workspace {
    noise_seeds: [i64; 3],
    noises: [PerlinNoise; 3],
    blob_size: f32,
    /// The prepared vertical positions of the blocks from `axes_from` up.
    axes: Vec<PerlinAxis3D>,
    axes_from: i32,
    marks: Vec<i8>,
}

thread_local! {
    static WORKSPACE: RefCell<Option<Workspace>> = const { RefCell::new(None) };
}

/// Decide the material of every block of the column at `x`, `y` from `z_from`
/// to `z_to` inclusive, writing one of [`STONE`], [`GRANITE`], [`DIORITE`] or
/// [`ANDESITE`], plus [`DEEP`] below the fade, per block, lowest first.
pub fn fill_stone_mix_column(
    settings: &StoneMixSettings,
    x: i32,
    y: i32,
    z_from: i32,
    z_to: i32,
    output: &mut [u8],
) -> Result<(), InvalidColumn> {
    let length = i64::from(z_to) - i64::from(z_from) + 1;
    if length <= 0 || length > MAX_COLUMN as i64 || output.len() != length as usize {
        return Err(InvalidColumn);
    }
    if !(settings.blob_size.is_finite() && settings.blob_size > 0.0) {
        return Err(InvalidColumn);
    }
    WORKSPACE.with(|workspace| {
        let mut workspace = workspace.borrow_mut();
        let workspace = workspace.get_or_insert_with(|| Workspace::new(settings));
        workspace.configure(settings);
        let axes = workspace.axes(z_from, z_to);
        let (axes, marks) = (&workspace.axes[axes], &mut workspace.marks);
        marks.clear();
        marks.resize(length as usize, 0);
        let column_x = PerlinNoise::prepare_axis_3d(f64::from(x as f32 / settings.blob_size));
        let column_y = PerlinNoise::prepare_axis_3d(f64::from(y as f32 / settings.blob_size));
        let bounds = PerlinColumnBounds::new(column_x, column_y);
        for (material, noise) in workspace.noises.iter().enumerate() {
            // The terrain asks for a value above the chance, the scan for one at
            // or above its threshold
            let threshold = settings.chances[material].next_up();
            let mut column = noise.prepare_column_3d(column_x, column_y);
            noise.mark_column_3d_descending_with(
                &mut column,
                &bounds,
                axes,
                threshold,
                material as i8 + 1,
                marks,
            );
        }
        for ((target, &mark), z) in output.iter_mut().zip(marks.iter()).zip(z_from..) {
            *target = mark as u8
                + if is_deep(settings.seed, x, y, z) {
                    DEEP
                } else {
                    0
                };
        }
    });
    Ok(())
}

impl Workspace {
    fn new(settings: &StoneMixSettings) -> Self {
        Self {
            noise_seeds: settings.noise_seeds,
            noises: settings.noise_seeds.map(PerlinNoise::new),
            blob_size: settings.blob_size,
            axes: Vec::new(),
            axes_from: 0,
            marks: Vec::new(),
        }
    }

    fn configure(&mut self, settings: &StoneMixSettings) {
        if self.noise_seeds != settings.noise_seeds {
            for (noise, &seed) in self.noises.iter_mut().zip(&settings.noise_seeds) {
                noise.set_seed(seed);
            }
            self.noise_seeds = settings.noise_seeds;
        }
        if self.blob_size.to_bits() != settings.blob_size.to_bits() {
            self.blob_size = settings.blob_size;
            self.axes.clear();
        }
    }

    /// The range of [`Self::axes`] holding the positions from `z_from` to
    /// `z_to`, preparing more of them first if needed. Columns of nearby
    /// blocks span much the same heights, so they are kept for later columns.
    fn axes(&mut self, z_from: i32, z_to: i32) -> std::ops::Range<usize> {
        let cached_to = self.axes_from + self.axes.len() as i32 - 1;
        if self.axes.is_empty() || z_from < self.axes_from || z_to > cached_to {
            let (from, to) = if self.axes.is_empty() {
                (z_from, z_to)
            } else {
                (z_from.min(self.axes_from), z_to.max(cached_to))
            };
            let blob_size = self.blob_size;
            self.axes.clear();
            self.axes.extend(
                (from..=to).map(|z| PerlinNoise::prepare_axis_3d(f64::from(z as f32 / blob_size))),
            );
            self.axes_from = from;
        }
        let start = (z_from - self.axes_from) as usize;
        start..start + (z_to - z_from + 1) as usize
    }
}

/// Whether the block is below the fade from the mix to tuff and deepslate,
/// which goes down from zero to a depth from zero to four drawn from the
/// position.
fn is_deep(seed: i64, x: i32, y: i32, z: i32) -> bool {
    z < 0 && (z < -4 || z < -fade_depth(seed, x, y, z))
}

/// Java's `fadeDepth`: a depth from 0 to 4 drawn from the position, uniformly
/// distributed.
fn fade_depth(seed: i64, x: i32, y: i32, z: i32) -> i32 {
    let mut hash = seed
        ^ i64::from(x).wrapping_mul(0x9E37_79B9_7F4A_7C15_u64 as i64)
        ^ i64::from(y).wrapping_mul(0xC2B2_AE3D_27D4_EB4F_u64 as i64)
        ^ i64::from(z).wrapping_mul(0x1656_67B1_9E37_79F9_u64 as i64);
    hash = (hash ^ ((hash as u64) >> 33) as i64).wrapping_mul(0xFF51_AFD7_ED55_8CCD_u64 as i64);
    hash = (hash ^ ((hash as u64) >> 33) as i64).wrapping_mul(0xC4CE_B9FE_1A85_EC53_u64 as i64);
    (hash ^ ((hash as u64) >> 33) as i64).rem_euclid(5) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    fn settings(seed: i64) -> StoneMixSettings {
        StoneMixSettings {
            seed,
            noise_seeds: [seed + 145_827_825, seed + 59_606_124, seed + 2],
            chances: [0.11, 0.12, 0.13],
            blob_size: 16.411,
        }
    }

    /// The terrain written out block by block, as Java does it.
    fn reference(settings: &StoneMixSettings, x: i32, y: i32, z: i32) -> u8 {
        let position = |value: i32| f64::from(value as f32 / settings.blob_size);
        let mut material = STONE;
        for (index, &seed) in settings.noise_seeds.iter().enumerate() {
            let noise = PerlinNoise::new(seed);
            if noise.get_perlin_noise_3d(position(x), position(y), position(z))
                > settings.chances[index]
            {
                material = index as u8 + 1;
                break;
            }
        }
        material
            + if is_deep(settings.seed, x, y, z) {
                DEEP
            } else {
                0
            }
    }

    #[test]
    fn columns_match_the_terrain_block_by_block() {
        for seed in [0, 12_345, -987_654_321_012] {
            let settings = settings(seed);
            for (x, y) in [(0, 0), (17, -3), (-250, 911), (100_000, -77)] {
                let (z_from, z_to) = (-70, 140);
                let mut output = vec![0u8; (z_to - z_from + 1) as usize];
                fill_stone_mix_column(&settings, x, y, z_from, z_to, &mut output).unwrap();
                for (z, &material) in (z_from..).zip(&output) {
                    assert_eq!(
                        reference(&settings, x, y, z),
                        material,
                        "seed {seed} at {x},{y},{z}"
                    );
                }
            }
        }
    }

    #[test]
    fn columns_of_other_heights_reuse_and_extend_the_prepared_positions() {
        let settings = settings(42);
        for (z_from, z_to) in [(10, 20), (-64, 15), (5, 300), (-64, 300), (0, 0)] {
            let mut output = vec![0u8; (z_to - z_from + 1) as usize];
            fill_stone_mix_column(&settings, 3, 4, z_from, z_to, &mut output).unwrap();
            for (z, &material) in (z_from..).zip(&output) {
                assert_eq!(reference(&settings, 3, 4, z), material);
            }
        }
    }

    #[test]
    fn the_fade_takes_at_most_four_blocks_below_zero() {
        let settings = settings(7);
        let mut depths = [0; 5];
        for x in 0..2000 {
            assert!(!is_deep(settings.seed, x, 1, 0));
            assert!(is_deep(settings.seed, x, 1, -5));
            depths[fade_depth(settings.seed, x, 1, -2) as usize] += 1;
        }
        assert!(depths.iter().all(|&count| count > 300), "{depths:?}");
    }

    #[test]
    fn invalid_columns_are_refused() {
        let settings = settings(1);
        assert_eq!(
            Err(InvalidColumn),
            fill_stone_mix_column(&settings, 0, 0, 5, 4, &mut [])
        );
        assert_eq!(
            Err(InvalidColumn),
            fill_stone_mix_column(&settings, 0, 0, 0, 3, &mut [0; 3])
        );
        let mut output = vec![0; MAX_COLUMN + 1];
        assert_eq!(
            Err(InvalidColumn),
            fill_stone_mix_column(&settings, 0, 0, 0, MAX_COLUMN as i32, &mut output)
        );
    }
}
