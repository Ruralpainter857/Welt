//! The first of several 3D Perlin noises to reach its threshold, for every
//! block of a column.
//!
//! Terrains and mixed materials that pick a material by trying noises in turn
//! (the Java `Terrain.STONE_MIX`, `Terrain.RESOURCES` and `MixedMaterial` in
//! blobs mode, among others) ask this for every block of the ground. A whole
//! column is decided at once with the column scan of [`PerlinNoise`]: lattice
//! cells whose noise cannot reach a threshold are passed over without
//! sampling, and the blocks a noise takes are not sampled again for the noises
//! after it.

use std::cell::RefCell;
use welt_core::noise::perlin::{PerlinAxis3D, PerlinColumnBounds};
use welt_core::noise::PerlinNoise;

/// The longest column that can be decided at once.
pub const MAX_COLUMN: usize = 4096;

/// The most noises that can be tried for one column.
pub const MAX_NOISES: usize = 64;

/// One of the noises to try, and where and up to where it is sampled.
///
/// A block at `v` along an axis is sampled at `f64::from(v as f32 /
/// blob_size) / scale`, the order and precision of the Java expressions
/// `v / blobSize` (single precision) and a following division by a scale in
/// double precision; a scale of one leaves the position unchanged.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Noise {
    pub seed: i64,
    /// The value the noise must reach.
    pub threshold: f32,
    pub blob_size: f32,
    pub scale: f64,
    /// The highest block for which the noise is tried.
    pub top: i32,
    /// If not zero, the threshold of a block at height `z` rises to
    /// `threshold + (z * z) as f32 / rise`, in single precision.
    pub rise: f32,
}

impl Noise {
    /// A noise tried at every height against a fixed threshold, unscaled.
    pub fn new(seed: i64, threshold: f32, blob_size: f32) -> Self {
        Self {
            seed,
            threshold,
            blob_size,
            scale: 1.0,
            top: i32::MAX,
            rise: 0.0,
        }
    }

    fn is_valid(&self) -> bool {
        self.blob_size.is_finite()
            && self.blob_size > 0.0
            && self.scale.is_finite()
            && self.scale > 0.0
            && self.rise.is_finite()
            && self.rise >= 0.0
    }

    /// The threshold of a block at height `z`.
    fn threshold_at(&self, z: i32) -> f32 {
        if self.rise == 0.0 {
            self.threshold
        } else {
            // The square wraps around as the Java int product does
            self.threshold + z.wrapping_mul(z) as f32 / self.rise
        }
    }

    /// The sampling position of a block coordinate along an axis.
    fn position(&self, value: i32) -> f64 {
        f64::from(value as f32 / self.blob_size) / self.scale
    }

    /// What identifies the noise exactly, floating point values by their bits.
    fn key(&self) -> (i64, u32, u32, u64, i32, u32) {
        (
            self.seed,
            self.threshold.to_bits(),
            self.blob_size.to_bits(),
            self.scale.to_bits(),
            self.top,
            self.rise.to_bits(),
        )
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidColumn;

/// Decide, for every block of the column at `x`, `y` from `z_from` to `z_to`
/// inclusive, lowest first, the first noise whose value there is at least its
/// threshold, of those tried at that height: its index plus one, or zero if
/// none is.
pub fn fill_first_match_column(
    noises: &[Noise],
    x: i32,
    y: i32,
    z_from: i32,
    z_to: i32,
    output: &mut [u8],
) -> Result<(), InvalidColumn> {
    let length = i64::from(z_to) - i64::from(z_from) + 1;
    if length <= 0
        || length > MAX_COLUMN as i64
        || output.len() != length as usize
        || noises.is_empty()
        || noises.len() > MAX_NOISES
        || !noises.iter().all(Noise::is_valid)
    {
        return Err(InvalidColumn);
    }
    WORKSPACES.with(|workspaces| {
        let mut workspaces = workspaces.borrow_mut();
        let workspace = Workspace::for_noises(&mut workspaces, noises);
        workspace.marks.clear();
        workspace.marks.resize(length as usize, 0);
        let Workspace {
            perlins,
            axis_sets,
            noise_axes,
            columns,
            marks,
            ..
        } = workspace;
        columns.clear();
        for set in axis_sets.iter_mut() {
            set.prepare(z_from, z_to);
            let column_x = set.axis(x);
            let column_y = set.axis(y);
            columns.push((
                column_x,
                column_y,
                PerlinColumnBounds::new(column_x, column_y),
            ));
        }
        for (index, (noise, perlin)) in noises.iter().zip(perlins.iter()).enumerate() {
            let top = z_to.min(noise.top);
            if top < z_from {
                continue;
            }
            let mark = (index + 1) as i8;
            let tried = &mut marks[..=(top - z_from) as usize];
            let set = noise_axes[index];
            let (column_x, column_y, bounds) = &columns[set];
            let mut column = perlin.prepare_column_3d(*column_x, *column_y);
            // A rising threshold is never below the base one, so the blocks that
            // reach the base one are the candidates, each checked on its own
            perlin.mark_column_3d_descending_with(
                &mut column,
                bounds,
                axis_sets[set].range(z_from, top),
                noise.threshold,
                mark,
                tried,
            );
            if noise.rise != 0.0 {
                let (position_x, position_y) = (noise.position(x), noise.position(y));
                for (target, z) in tried.iter_mut().zip(z_from..) {
                    if *target == mark
                        && perlin.get_perlin_noise_3d(position_x, position_y, noise.position(z))
                            < noise.threshold_at(z)
                    {
                        *target = 0;
                    }
                }
            }
        }
        for (target, &mark) in output.iter_mut().zip(marks.iter()) {
            *target = mark as u8;
        }
    });
    Ok(())
}

/// The noises of one configuration, ready to be sampled, with the vertical
/// positions prepared for earlier columns.
struct Workspace {
    keys: Vec<(i64, u32, u32, u64, i32, u32)>,
    perlins: Vec<PerlinNoise>,
    /// One set of prepared positions per distinct blob size and scale.
    axis_sets: Vec<AxisSet>,
    /// The index into `axis_sets` of each noise.
    noise_axes: Vec<usize>,
    /// The horizontal positions of the column in each set and their bounds.
    columns: Vec<(PerlinAxis3D, PerlinAxis3D, PerlinColumnBounds)>,
    marks: Vec<i8>,
}

/// Configurations kept per thread: an export usually alternates between few.
const KEPT_CONFIGURATIONS: usize = 4;

thread_local! {
    static WORKSPACES: RefCell<Vec<Workspace>> = const { RefCell::new(Vec::new()) };
}

impl Workspace {
    /// The workspace of `noises`, made the most recently used one.
    fn for_noises<'a>(workspaces: &'a mut Vec<Workspace>, noises: &[Noise]) -> &'a mut Workspace {
        let found = workspaces.iter().position(|workspace| {
            workspace.keys.len() == noises.len()
                && workspace
                    .keys
                    .iter()
                    .zip(noises)
                    .all(|(key, noise)| *key == noise.key())
        });
        let workspace = match found {
            Some(index) => workspaces.remove(index),
            None => {
                if workspaces.len() == KEPT_CONFIGURATIONS {
                    workspaces.pop();
                }
                Workspace::new(noises)
            }
        };
        workspaces.insert(0, workspace);
        &mut workspaces[0]
    }

    fn new(noises: &[Noise]) -> Self {
        let mut axis_sets: Vec<AxisSet> = Vec::new();
        let mut noise_axes = Vec::with_capacity(noises.len());
        for noise in noises {
            let set = match axis_sets.iter().position(|set| set.serves(noise)) {
                Some(set) => set,
                None => {
                    axis_sets.push(AxisSet::new(noise.blob_size, noise.scale));
                    axis_sets.len() - 1
                }
            };
            noise_axes.push(set);
        }
        Self {
            keys: noises.iter().map(Noise::key).collect(),
            perlins: noises
                .iter()
                .map(|noise| PerlinNoise::new(noise.seed))
                .collect(),
            axis_sets,
            noise_axes,
            columns: Vec::new(),
            marks: Vec::new(),
        }
    }
}

/// The prepared vertical positions of one blob size and scale, from `from` up.
/// Columns of nearby blocks span much the same heights, so they are kept for
/// later columns and only extended when a column reaches beyond them.
struct AxisSet {
    blob_size: f32,
    scale: f64,
    from: i32,
    axes: Vec<PerlinAxis3D>,
}

impl AxisSet {
    fn new(blob_size: f32, scale: f64) -> Self {
        Self {
            blob_size,
            scale,
            from: 0,
            axes: Vec::new(),
        }
    }

    fn serves(&self, noise: &Noise) -> bool {
        self.blob_size.to_bits() == noise.blob_size.to_bits()
            && self.scale.to_bits() == noise.scale.to_bits()
    }

    fn axis(&self, value: i32) -> PerlinAxis3D {
        PerlinNoise::prepare_axis_3d(f64::from(value as f32 / self.blob_size) / self.scale)
    }

    fn prepare(&mut self, z_from: i32, z_to: i32) {
        let to = self.from + self.axes.len() as i32 - 1;
        if !self.axes.is_empty() && z_from >= self.from && z_to <= to {
            return;
        }
        let (from, to) = if self.axes.is_empty() {
            (z_from, z_to)
        } else {
            (z_from.min(self.from), z_to.max(to))
        };
        let axes = (from..=to).map(|z| self.axis(z)).collect();
        self.axes = axes;
        self.from = from;
    }

    /// The positions from `z_from` to `z_to`, which must have been prepared.
    fn range(&self, z_from: i32, z_to: i32) -> &[PerlinAxis3D] {
        let start = (z_from - self.from) as usize;
        &self.axes[start..start + (z_to - z_from + 1) as usize]
    }
}

/// Decide, for every block of the column at `x`, `y` from `z_from` up, one
/// per entry of `biases`, whether `(value + offset) - bias > level` in single
/// precision, or `(value - bias) + offset > level` if `bias_first`, as the
/// Java caverns and chasms decide where to carve: one for yes, zero for no.
/// The noise is sampled at `x` and `y` divided by `horizontal_blob_size` and
/// the height divided by `vertical_blob_size`, in single precision.
///
/// Only blocks whose noise reaches the lowest value that could pass, with a
/// margin far wider than the rounding of the expression, are sampled exactly;
/// the column scan passes over the others without sampling.
#[allow(clippy::too_many_arguments)]
pub fn fill_biased_column(
    seed: i64,
    horizontal_blob_size: f32,
    vertical_blob_size: f32,
    x: i32,
    y: i32,
    z_from: i32,
    offset: f32,
    bias_first: bool,
    level: f32,
    biases: &[f32],
    output: &mut [u8],
) -> Result<(), InvalidColumn> {
    let length = biases.len();
    let blob_sizes_valid = [horizontal_blob_size, vertical_blob_size]
        .iter()
        .all(|size| size.is_finite() && *size > 0.0);
    if length == 0
        || length > MAX_COLUMN
        || output.len() != length
        || !blob_sizes_valid
        || !(offset.is_finite() && level.is_finite())
        || !biases.iter().all(|bias| bias.is_finite())
        || i64::from(z_from) + length as i64 - 1 > i64::from(i32::MAX)
    {
        return Err(InvalidColumn);
    }
    let z_to = z_from + (length as i32 - 1);
    let lowest_bias = biases.iter().copied().fold(f32::INFINITY, f32::min);
    let lowest = f64::from(level) - f64::from(offset) + f64::from(lowest_bias) - BIASED_MARGIN;
    let candidate = (lowest as f32).next_down();
    BIASED_WORKSPACES.with(|workspaces| {
        let mut workspaces = workspaces.borrow_mut();
        // Layers such as the chasms alternate between several noises column by
        // column, so a few are kept, the most recently used first
        let found = workspaces.iter().position(|workspace| {
            workspace.seed == seed
                && workspace
                    .axes
                    .serves(&Noise::new(seed, 0.0, vertical_blob_size))
        });
        let workspace = match found {
            Some(index) => workspaces.remove(index),
            None => {
                if workspaces.len() == KEPT_CONFIGURATIONS {
                    workspaces.pop();
                }
                BiasedWorkspace {
                    seed,
                    perlin: PerlinNoise::new(seed),
                    axes: AxisSet::new(vertical_blob_size, 1.0),
                    marks: Vec::new(),
                }
            }
        };
        workspaces.insert(0, workspace);
        let workspace = &mut workspaces[0];
        workspace.axes.prepare(z_from, z_to);
        workspace.marks.clear();
        workspace.marks.resize(length, 0);
        let position = |value: i32, size: f32| f64::from(value as f32 / size);
        let (position_x, position_y) = (
            position(x, horizontal_blob_size),
            position(y, horizontal_blob_size),
        );
        let column_x = PerlinNoise::prepare_axis_3d(position_x);
        let column_y = PerlinNoise::prepare_axis_3d(position_y);
        let mut column = workspace.perlin.prepare_column_3d(column_x, column_y);
        workspace.perlin.mark_column_3d_descending_with(
            &mut column,
            &PerlinColumnBounds::new(column_x, column_y),
            workspace.axes.range(z_from, z_to),
            candidate,
            1,
            &mut workspace.marks,
        );
        for (((target, &mark), &bias), z) in output
            .iter_mut()
            .zip(workspace.marks.iter())
            .zip(biases)
            .zip(z_from..)
        {
            *target = if mark != 0 {
                let value = workspace.perlin.get_perlin_noise_3d(
                    position_x,
                    position_y,
                    position(z, vertical_blob_size),
                );
                let passes = if bias_first {
                    (value - bias) + offset > level
                } else {
                    (value + offset) - bias > level
                };
                passes as u8
            } else {
                0
            };
        }
    });
    Ok(())
}

/// How far below the exact boundary the candidates of [`fill_biased_column`]
/// start: thousands of times the rounding error of its expression.
const BIASED_MARGIN: f64 = 1.0e-4;

struct BiasedWorkspace {
    seed: i64,
    perlin: PerlinNoise,
    axes: AxisSet,
    marks: Vec<i8>,
}

thread_local! {
    static BIASED_WORKSPACES: RefCell<Vec<BiasedWorkspace>> = const { RefCell::new(Vec::new()) };
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Each block on its own, as Java decides it.
    fn reference(noises: &[Noise], x: i32, y: i32, z: i32) -> u8 {
        for (index, noise) in noises.iter().enumerate() {
            if z > noise.top {
                continue;
            }
            let value = PerlinNoise::new(noise.seed).get_perlin_noise_3d(
                noise.position(x),
                noise.position(y),
                noise.position(z),
            );
            if value >= noise.threshold_at(z) {
                return index as u8 + 1;
            }
        }
        0
    }

    fn check(noises: &[Noise], columns: &[(i32, i32, i32, i32)]) {
        for &(x, y, z_from, z_to) in columns {
            let mut output = vec![0; (z_to - z_from + 1) as usize];
            fill_first_match_column(noises, x, y, z_from, z_to, &mut output).unwrap();
            for (z, &decided) in (z_from..).zip(&output) {
                assert_eq!(reference(noises, x, y, z), decided, "{x},{y},{z}");
            }
        }
    }

    const COLUMNS: [(i32, i32, i32, i32); 5] = [
        (0, 0, -64, 100),
        (17, -3, 10, 20),
        (-250, 911, -70, 320),
        (100_000, -77, 0, 0),
        (5, 5, 200, 380),
    ];

    #[test]
    fn noises_of_one_scale_match_block_by_block() {
        let noises = [
            Noise::new(11, 0.12, 16.411),
            Noise::new(12, 0.1, 16.411),
            Noise::new(13, 0.05, 16.411),
        ];
        check(&noises, &COLUMNS);
    }

    #[test]
    fn noises_of_different_scales_and_sizes_match_block_by_block() {
        let noises = [
            Noise {
                scale: 0.5,
                ..Noise::new(-5, 0.2, 4.099)
            },
            Noise {
                scale: 2.0,
                ..Noise::new(900_000_000_123, 0.0, 4.099)
            },
            Noise::new(7, -0.1, 16.411),
            Noise {
                scale: 2.0,
                ..Noise::new(8, 0.15, 4.099)
            },
        ];
        check(&noises, &COLUMNS);
    }

    #[test]
    fn noises_limited_in_height_and_rising_thresholds_match_block_by_block() {
        let noises = [
            Noise {
                top: 16,
                ..Noise::new(21, 0.05, 4.099)
            },
            Noise {
                top: 80,
                rise: 65536.0,
                ..Noise::new(22, 0.0, 4.099)
            },
            Noise {
                rise: 2048.0,
                ..Noise::new(23, -0.2, 16.411)
            },
            Noise {
                top: -100,
                ..Noise::new(24, -1.0, 4.099)
            },
        ];
        check(&noises, &COLUMNS);
    }

    #[test]
    fn alternating_configurations_keep_their_own_noises() {
        let first = [Noise::new(1, 0.1, 16.411), Noise::new(2, 0.1, 16.411)];
        let second = [
            Noise::new(1, 0.1, 16.411),
            Noise {
                scale: 1.5,
                ..Noise::new(2, 0.1, 16.411)
            },
        ];
        for _ in 0..2 {
            check(&first, &COLUMNS[..2]);
            check(&second, &COLUMNS[..2]);
        }
    }

    /// The caverns and chasms expressions for each block on its own.
    fn biased_reference(seed: i64, x: i32, y: i32, z: i32, bias: f32, bias_first: bool) -> u8 {
        let value = PerlinNoise::new(seed).get_perlin_noise_3d(
            f64::from(x as f32 / 13.123),
            f64::from(y as f32 / 13.123),
            f64::from(z as f32 / 16.411),
        );
        let passes = if bias_first {
            (value - bias) + 0.5 > 0.5
        } else {
            (value + 0.5) - bias > 0.5
        };
        passes as u8
    }

    #[test]
    fn biased_columns_match_block_by_block() {
        for bias_first in [false, true] {
            for seed in [37, -1_234_567_890_123] {
                for &(x, y, z_from, z_to) in &COLUMNS {
                    let biases: Vec<f32> = (z_from..=z_to)
                        .map(|z| match z.rem_euclid(7) {
                            0 => 0.5,
                            1 => 0.0,
                            2 => -0.1,
                            _ => 0.2333 + (z as f32 * 0.001),
                        })
                        .collect();
                    let mut output = vec![0; biases.len()];
                    fill_biased_column(
                        seed,
                        13.123,
                        16.411,
                        x,
                        y,
                        z_from,
                        0.5,
                        bias_first,
                        0.5,
                        &biases,
                        &mut output,
                    )
                    .unwrap();
                    for ((z, &decided), &bias) in (z_from..).zip(&output).zip(&biases) {
                        assert_eq!(
                            biased_reference(seed, x, y, z, bias, bias_first),
                            decided,
                            "{seed} at {x},{y},{z}"
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn invalid_biased_columns_are_refused() {
        let mut output = [0; 2];
        assert_eq!(
            Err(InvalidColumn),
            fill_biased_column(
                1,
                13.123,
                16.411,
                0,
                0,
                0,
                0.5,
                false,
                0.5,
                &[0.1, f32::NAN],
                &mut output
            )
        );
        assert_eq!(
            Err(InvalidColumn),
            fill_biased_column(
                1,
                0.0,
                16.411,
                0,
                0,
                0,
                0.5,
                false,
                0.5,
                &[0.1, 0.2],
                &mut output
            )
        );
        assert_eq!(
            Err(InvalidColumn),
            fill_biased_column(
                1,
                13.123,
                16.411,
                0,
                0,
                0,
                0.5,
                false,
                0.5,
                &[0.1],
                &mut output
            )
        );
    }

    #[test]
    fn invalid_columns_are_refused() {
        let noises = [Noise::new(1, 0.1, 16.411)];
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&noises, 0, 0, 5, 4, &mut [])
        );
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&noises, 0, 0, 0, 3, &mut [0; 3])
        );
        let zero_scale = [Noise {
            scale: 0.0,
            ..noises[0]
        }];
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&zero_scale, 0, 0, 0, 0, &mut [0])
        );
        let falling = [Noise {
            rise: -1.0,
            ..noises[0]
        }];
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&falling, 0, 0, 0, 0, &mut [0])
        );
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&[], 0, 0, 0, 0, &mut [0])
        );
    }
}
