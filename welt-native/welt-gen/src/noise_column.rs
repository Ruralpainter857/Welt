//! The first of several 3D Perlin noises to reach its threshold, for every
//! block of a column.
//!
//! Terrains and mixed materials that pick a material by trying noises in turn
//! (the Java `Terrain.STONE_MIX` and `MixedMaterial` in blobs mode) ask this
//! for every block of the ground. A whole column is decided at once with the
//! column scan of [`PerlinNoise`]: lattice cells whose noise cannot reach a
//! threshold are passed over without sampling, and the blocks a noise takes
//! are not sampled again for the noises after it.

use std::cell::RefCell;
use welt_core::noise::perlin::{PerlinAxis3D, PerlinColumnBounds};
use welt_core::noise::PerlinNoise;

/// The longest column that can be decided at once.
pub const MAX_COLUMN: usize = 4096;

/// The most noises that can be tried for one column.
pub const MAX_NOISES: usize = 64;

/// The noises to try, in order, and where they are sampled.
///
/// A block at `v` along an axis is sampled at `f64::from(v as f32 /
/// blob_size) / scales[i]` for noise `i`, the order and precision of the Java
/// expressions `v / blobSize` (single precision) and a following division by a
/// scale in double precision; a scale of one leaves the position unchanged.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct NoiseColumn<'a> {
    /// The seed of each noise.
    pub seeds: &'a [i64],
    /// The value each noise must reach.
    pub thresholds: &'a [f32],
    /// The scale of each noise.
    pub scales: &'a [f64],
    pub blob_size: f32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidColumn;

/// Decide, for every block of the column at `x`, `y` from `z_from` to `z_to`
/// inclusive, lowest first, the first noise whose value there is at least its
/// threshold: its index plus one, or zero if none is.
pub fn fill_first_match_column(
    noises: &NoiseColumn,
    x: i32,
    y: i32,
    z_from: i32,
    z_to: i32,
    output: &mut [u8],
) -> Result<(), InvalidColumn> {
    let length = i64::from(z_to) - i64::from(z_from) + 1;
    let count = noises.seeds.len();
    if length <= 0
        || length > MAX_COLUMN as i64
        || output.len() != length as usize
        || count == 0
        || count > MAX_NOISES
        || noises.thresholds.len() != count
        || noises.scales.len() != count
        || !(noises.blob_size.is_finite() && noises.blob_size > 0.0)
        || noises
            .scales
            .iter()
            .any(|&scale| !(scale.is_finite() && scale > 0.0))
    {
        return Err(InvalidColumn);
    }
    WORKSPACES.with(|workspaces| {
        let mut workspaces = workspaces.borrow_mut();
        let workspace = Workspace::for_noises(&mut workspaces, noises);
        workspace.marks.clear();
        workspace.marks.resize(length as usize, 0);
        let Workspace {
            noises: perlins,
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
        for (index, perlin) in perlins.iter().enumerate() {
            let set = noise_axes[index];
            let (column_x, column_y, bounds) = &columns[set];
            let mut column = perlin.prepare_column_3d(*column_x, *column_y);
            perlin.mark_column_3d_descending_with(
                &mut column,
                bounds,
                axis_sets[set].range(z_from, z_to),
                noises.thresholds[index],
                (index + 1) as i8,
                marks,
            );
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
    seeds: Vec<i64>,
    scales: Vec<u64>,
    blob_size: u32,
    noises: Vec<PerlinNoise>,
    /// One set of prepared positions per distinct scale.
    axis_sets: Vec<AxisSet>,
    /// The index into `axis_sets` of each noise.
    noise_axes: Vec<usize>,
    /// The horizontal positions of the column at each scale and their bounds.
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
    fn for_noises<'a>(
        workspaces: &'a mut Vec<Workspace>,
        noises: &NoiseColumn,
    ) -> &'a mut Workspace {
        let scales: Vec<u64> = noises.scales.iter().map(|scale| scale.to_bits()).collect();
        let blob_size = noises.blob_size.to_bits();
        let found = workspaces.iter().position(|workspace| {
            workspace.seeds == noises.seeds
                && workspace.scales == scales
                && workspace.blob_size == blob_size
        });
        let workspace = match found {
            Some(index) => workspaces.remove(index),
            None => {
                if workspaces.len() == KEPT_CONFIGURATIONS {
                    workspaces.pop();
                }
                Workspace::new(noises, scales, blob_size)
            }
        };
        workspaces.insert(0, workspace);
        &mut workspaces[0]
    }

    fn new(noises: &NoiseColumn, scales: Vec<u64>, blob_size: u32) -> Self {
        let mut axis_sets: Vec<AxisSet> = Vec::new();
        let mut noise_axes = Vec::with_capacity(scales.len());
        for &scale in &scales {
            let set = match axis_sets
                .iter()
                .position(|set| set.scale.to_bits() == scale)
            {
                Some(set) => set,
                None => {
                    axis_sets.push(AxisSet::new(noises.blob_size, f64::from_bits(scale)));
                    axis_sets.len() - 1
                }
            };
            noise_axes.push(set);
        }
        Self {
            seeds: noises.seeds.to_vec(),
            scales,
            blob_size,
            noises: noises
                .seeds
                .iter()
                .map(|&seed| PerlinNoise::new(seed))
                .collect(),
            axis_sets,
            noise_axes,
            columns: Vec::new(),
            marks: Vec::new(),
        }
    }
}

/// The prepared vertical positions at one scale, from `from` up. Columns of
/// nearby blocks span much the same heights, so they are kept for later
/// columns and only extended when a column reaches beyond them.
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

#[cfg(test)]
mod tests {
    use super::*;

    /// Each block on its own, as Java decides it.
    fn reference(noises: &NoiseColumn, x: i32, y: i32, z: i32) -> u8 {
        let position = |value: i32, scale: f64| f64::from(value as f32 / noises.blob_size) / scale;
        for (index, &seed) in noises.seeds.iter().enumerate() {
            let scale = noises.scales[index];
            let value = PerlinNoise::new(seed).get_perlin_noise_3d(
                position(x, scale),
                position(y, scale),
                position(z, scale),
            );
            if value >= noises.thresholds[index] {
                return index as u8 + 1;
            }
        }
        0
    }

    fn check(noises: &NoiseColumn, columns: &[(i32, i32, i32, i32)]) {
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
        let noises = NoiseColumn {
            seeds: &[11, 12, 13],
            thresholds: &[0.12, 0.1, 0.05],
            scales: &[1.0; 3],
            blob_size: 16.411,
        };
        check(&noises, &COLUMNS);
    }

    #[test]
    fn noises_of_different_scales_match_block_by_block() {
        let noises = NoiseColumn {
            seeds: &[-5, 900_000_000_123, 7, 8],
            thresholds: &[0.2, 0.0, -0.1, 0.15],
            scales: &[0.5, 2.0, 1.0, 2.0],
            blob_size: 4.099,
        };
        check(&noises, &COLUMNS);
    }

    #[test]
    fn alternating_configurations_keep_their_own_noises() {
        let first = NoiseColumn {
            seeds: &[1, 2],
            thresholds: &[0.1, 0.1],
            scales: &[1.0, 1.0],
            blob_size: 16.411,
        };
        let second = NoiseColumn {
            seeds: &[1, 2],
            thresholds: &[0.1, 0.1],
            scales: &[1.0, 1.5],
            blob_size: 16.411,
        };
        for _ in 0..2 {
            check(&first, &COLUMNS[..2]);
            check(&second, &COLUMNS[..2]);
        }
    }

    #[test]
    fn invalid_columns_are_refused() {
        let noises = NoiseColumn {
            seeds: &[1],
            thresholds: &[0.1],
            scales: &[1.0],
            blob_size: 16.411,
        };
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&noises, 0, 0, 5, 4, &mut [])
        );
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&noises, 0, 0, 0, 3, &mut [0; 3])
        );
        let zero_scale = NoiseColumn {
            scales: &[0.0],
            ..noises
        };
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&zero_scale, 0, 0, 0, 0, &mut [0])
        );
        let mismatched = NoiseColumn {
            thresholds: &[0.1, 0.2],
            ..noises
        };
        assert_eq!(
            Err(InvalidColumn),
            fill_first_match_column(&mismatched, 0, 0, 0, 0, &mut [0])
        );
    }
}
