//! WMF1 deterministic material selection shared by previews and the fused viewport.
//!
//! Mode 2 picks a row by blob noise and mode 3 by layer, as `MixedMaterial` does; mode 4 is the clay, sand,
//! gravel and grass choice of the beach terrains, with rows in that order; mode 5 picks the first row whose noise
//! exceeds its threshold, as the rock, stone mix and netherlike terrains do; mode 6 picks one of the layers of the
//! mesa terrain by the surface height shifted by two dimensional noise; mode 7 picks the first row whose noise reaches
//! its threshold at or below its highest level, as the resources terrain does, with rows of 32 bytes.
use crate::noise::PerlinNoise;

pub const HEADER: usize = 96;
fn int(data: &[u8], p: usize) -> i32 {
    i32::from_le_bytes(data[p..p + 4].try_into().unwrap())
}
fn float(data: &[u8], p: usize) -> f32 {
    f32::from_bits(int(data, p) as u32)
}
fn double(data: &[u8], p: usize) -> f64 {
    f64::from_le_bytes(data[p..p + 8].try_into().unwrap())
}

/// Evaluate every threshold in the historical reverse order; lower rows have final priority.
pub fn blob_choice(rows: usize, mut noise_and_threshold: impl FnMut(usize) -> (f32, f32)) -> usize {
    let mut selected = rows - 1;
    for row in (0..rows - 1).rev() {
        let (noise, threshold) = noise_and_threshold(row);
        if noise >= threshold {
            selected = row;
        }
    }
    selected
}

/// Exact for the f32 input domain, including Java saturation and negative half ties.
pub fn round(value: f32) -> i32 {
    (value as f64 + 0.5).floor() as i32
}
/// Match Java's double intermediate followed by a float store after each mutation.
#[expect(
    clippy::too_many_arguments,
    reason = "mirrors the Java material layer parameters"
)]
pub fn layered_index(
    mut z: f32,
    variation: Option<(f64, i32)>,
    repeat: bool,
    slope_x: f64,
    slope_y: f64,
    x: i32,
    y: i32,
    count: i32,
) -> usize {
    if let Some((value, offset)) = variation {
        z = (z as f64 + (value - offset as f64)) as f32;
    }
    if repeat && slope_x != 0.0 {
        z = (z as f64 + slope_x * x as f64) as f32;
    }
    if repeat && slope_y != 0.0 {
        z = (z as f64 + slope_y * y as f64) as f32;
    }
    let rounded = round(z);
    if repeat {
        rounded.rem_euclid(count) as usize
    } else {
        rounded.clamp(0, count - 1) as usize
    }
}

#[derive(Default)]
pub struct Workspace {
    noises: Box<[PerlinNoise]>,
    seed: i64,
}
#[derive(Clone, Copy)]
pub struct Field<'a> {
    data: &'a [u8],
    rows: usize,
    mode: i32,
    count: i32,
    octaves: usize,
}
impl<'a> Field<'a> {
    /// Borrow selector settings only until the owning JNI frame returns.
    pub fn read(data: &'a [u8]) -> Option<Self> {
        if data.len() < HEADER
            || int(data, 0) != 0x31464d57
            || int(data, 4) != 1
            || int(data, 72) as usize != data.len()
            || data[76..80].iter().any(|v| *v != 0)
            || data[88..96].iter().any(|v| *v != 0)
        {
            return None;
        }
        let (mode, rows, count, repeat, octaves) = (
            int(data, 8),
            int(data, 12),
            int(data, 16),
            int(data, 20),
            int(data, 28),
        );
        if !matches!(mode, 2..=8)
            || !(2..=256).contains(&rows)
            || !(0..=1).contains(&repeat)
            || !(0..=10).contains(&octaves)
            || data.len() != HEADER + rows as usize * row_size(mode)
        {
            return None;
        }
        if mode == 8 {
            // A material per block drawn from a hash of its position, the rows repeated by their occurrences
            if octaves != 0
                || !(1..=1_000_000).contains(&count)
                || !occurrences_add_up(data, rows as usize, count)
            {
                return None;
            }
        } else if mode == 7 {
            // Each row but the last has its noise's seed offset at 0, blob size at 8, threshold at 12, highest level
            // at 16 and flags at 20 (1: the threshold rises with the square of the height, as for lava); every row
            // has its colour at 24
            if !(2..=16).contains(&rows)
                || count != 0
                || repeat != 0
                || octaves != 0
                || (0..rows as usize - 1).any(|row| {
                    let p = HEADER + row * 32;
                    let blob = float(data, p + 8);
                    !(blob.is_finite() && blob > 0.0)
                        || !float(data, p + 12).is_finite()
                        || !(0..=1).contains(&int(data, p + 20))
                })
            {
                return None;
            }
        } else if mode == 6 {
            // One noise with its seed offset at 32, sampled at the four blob sizes at 56, 60, 64 and 68; a row per
            // layer
            if count != 0
                || repeat != 0
                || octaves != 0
                || (0..4).any(|index| {
                    let blob = float(data, 56 + index * 4);
                    !(blob.is_finite() && blob > 0.0)
                })
            {
                return None;
            }
        } else if mode == 5 {
            // Up to three noises: the seed offset of the noise of row r at 32 + 8r and its blob size at 56 + 4r,
            // its threshold as a double at the start of the row; the last row has no noise. Repeat 1 selects the
            // second colour of the rows below the surface fade of the stone mix.
            if !(2..=4).contains(&rows)
                || count != 0
                || !(0..=1).contains(&repeat)
                || octaves != 0
                || (0..rows as usize - 1).any(|row| {
                    let blob = float(data, 56 + row * 4);
                    !(blob.is_finite() && blob > 0.0)
                        || !double(data, HEADER + row * 16).is_finite()
                })
            {
                return None;
            }
        } else if mode == 4 {
            // Seed offsets of the sand and clay noise at 32 and 40, the clay, sand and gravel chances at 48, 52
            // and 56 and the small and huge blob sizes at 60 and 64
            if rows != 4
                || count != 0
                || repeat != 0
                || octaves != 0
                || [48, 52, 56].iter().any(|&p| !float(data, p).is_finite())
                || [60, 64]
                    .iter()
                    .any(|&p| !(float(data, p).is_finite() && float(data, p) > 0.0))
            {
                return None;
            }
        } else if mode == 2 {
            if count != 0 || !float(data, 24).is_finite() || float(data, 24) <= 0.0 {
                return None;
            }
            for row in 0..rows as usize - 1 {
                let scale = float(data, HEADER + row * 16) * float(data, 24);
                if !scale.is_finite()
                    || scale <= 0.0
                    || !float(data, HEADER + row * 16 + 4).is_finite()
                {
                    return None;
                }
            }
        } else {
            if !(1..=1_000_000).contains(&count)
                || !double(data, 48).is_finite()
                || !double(data, 56).is_finite()
            {
                return None;
            }
            let mut total = 0_i64;
            for row in 0..rows as usize {
                let occurrence = int(data, HEADER + row * 16 + 12);
                if occurrence <= 0 {
                    return None;
                }
                total += occurrence as i64;
            }
            if total != count as i64 {
                return None;
            }
            if octaves > 0
                && (!double(data, 32).is_finite()
                    || double(data, 32) <= 0.0
                    || !double(data, 40).is_finite())
            {
                return None;
            }
        }
        Some(Self {
            data,
            rows: rows as usize,
            mode,
            count,
            octaves: octaves as usize,
        })
    }
    /// Validate all possible Perlin inputs before any viewport output is written.
    pub fn supports_domain(&self, maximum_coordinate: f64) -> bool {
        if !maximum_coordinate.is_finite() || maximum_coordinate < 0.0 {
            return false;
        }
        if self.mode == 8 {
            true
        } else if self.mode == 7 {
            (0..self.rows - 1).all(|row| {
                maximum_coordinate / float(self.data, HEADER + row * 32 + 8) as f64
                    <= (1_u64 << 30) as f64
            })
        } else if self.mode == 6 {
            (0..4).all(|index| {
                maximum_coordinate / float(self.data, 56 + index * 4) as f64 <= (1_u64 << 30) as f64
            })
        } else if self.mode == 5 {
            (0..self.rows - 1).all(|row| {
                maximum_coordinate / float(self.data, 56 + row * 4) as f64 <= (1_u64 << 30) as f64
            })
        } else if self.mode == 4 {
            maximum_coordinate / float(self.data, 60).min(float(self.data, 64)) as f64
                <= (1_u64 << 30) as f64
        } else if self.mode == 2 {
            (0..self.rows - 1).all(|row| {
                maximum_coordinate
                    / 4.099_f32 as f64
                    / (float(self.data, HEADER + row * 16) * float(self.data, 24)) as f64
                    <= (1_u64 << 30) as f64
            })
        } else {
            self.octaves == 0
                || maximum_coordinate.max(self.count as f64)
                    / 65.537_f32 as f64
                    / double(self.data, 32)
                    * (1_u64 << (self.octaves - 1)) as f64
                    <= (1_u64 << 30) as f64
        }
    }
    pub fn noise_count(&self) -> usize {
        if self.mode == 8 {
            0
        } else if self.mode == 7 {
            self.rows - 1
        } else if self.mode == 6 {
            1
        } else if self.mode == 5 {
            self.rows - 1
        } else if self.mode == 4 {
            2
        } else if self.mode == 2 {
            self.rows - 1
        } else if self.octaves > 0 {
            1
        } else {
            0
        }
    }
    pub fn prepare(&self, seed: i64, worker: &mut Workspace) {
        let count = self.noise_count();
        // Keep exact-sized storage: historical capacities across changing model slots
        // must not accumulate beyond the frame's total generator budget.
        if worker.noises.len() != count {
            worker.noises = (0..count).map(|_| PerlinNoise::new(0)).collect();
        }
        worker.seed = seed;
        if self.mode == 8 {
            return;
        }
        if self.mode == 7 {
            for (row, noise) in worker.noises.iter_mut().enumerate() {
                let p = HEADER + row * 32;
                let offset = i64::from_le_bytes(self.data[p..p + 8].try_into().unwrap());
                noise.set_seed(seed.wrapping_add(offset));
            }
            return;
        }
        if matches!(self.mode, 4..=6) {
            for (index, noise) in worker.noises.iter_mut().enumerate() {
                let offset = i64::from_le_bytes(
                    self.data[32 + index * 8..40 + index * 8]
                        .try_into()
                        .unwrap(),
                );
                noise.set_seed(seed.wrapping_add(offset));
            }
            return;
        }
        let base = if self.mode == 2 {
            seed.wrapping_add(1)
        } else {
            seed.wrapping_add(i64::from_le_bytes(self.data[80..88].try_into().unwrap()))
        };
        for (index, noise) in worker.noises.iter_mut().enumerate() {
            noise.set_seed(base.wrapping_add(index as i64));
        }
    }
    pub fn colour(
        &self,
        worker: &Workspace,
        x: i32,
        y: i32,
        surface: f32,
        height: i32,
        relative_layers: bool,
    ) -> i32 {
        if self.mode == 8 {
            return self.noise_colour(worker.seed, x, y, surface.floor() as i32);
        } else if self.mode == 4 {
            return int(
                self.data,
                HEADER + self.beach_row(worker, x, y, round(surface)) * 16 + 8,
            );
        } else if self.mode == 5 {
            return self.cascade_colour(worker, x, y, round(surface));
        } else if self.mode == 6 {
            return int(
                self.data,
                HEADER + self.mesa_row(worker, x, y, surface) * 16 + 8,
            );
        } else if self.mode == 7 {
            return int(
                self.data,
                HEADER + self.leveled_row(worker, x, y, round(surface)) * 32 + 24,
            );
        }
        if self.mode == 2 {
            let xx = (x as f32 / 4.099_f32) as f64;
            let yy = (y as f32 / 4.099_f32) as f64;
            let zz = (surface / 4.099_f32) as f64;
            let selected = blob_choice(self.rows, |row| {
                let p = HEADER + row * 16;
                let scale = (float(self.data, p) * float(self.data, 24)) as f64;
                (
                    worker.noises[row].get_perlin_noise_3d(xx / scale, yy / scale, zz / scale),
                    float(self.data, p + 4),
                )
            });
            int(self.data, HEADER + selected * 16 + 8)
        } else {
            let z = if relative_layers {
                if self.count - 1 > height {
                    return int(self.data, 68);
                }
                (self.count - 1) as f32
            } else {
                surface
            };
            let variation = if self.octaves == 0 {
                None
            } else {
                let scale = double(self.data, 32);
                let xx = x as f64 / 65.537_f32 as f64 / scale;
                let yy = y as f64 / 65.537_f32 as f64 / scale;
                let zz = z as f64 / 65.537_f32 as f64 / scale;
                let mut noise = 0.0_f64;
                for octave in 0..self.octaves {
                    let factor = (1_u64 << octave) as f64;
                    noise +=
                        worker.noises[0].get_perlin_noise_3d(xx * factor, yy * factor, zz * factor)
                            as f64;
                }
                Some((
                    (noise / self.octaves as f64 + 0.5) * double(self.data, 40),
                    int(self.data, 64),
                ))
            };
            let selected = layered_index(
                z,
                variation,
                int(self.data, 20) != 0,
                double(self.data, 48),
                double(self.data, 56),
                x,
                y,
                self.count,
            );
            let mut from_top = self.count - 1 - selected as i32;
            for row in 0..self.rows {
                let at = HEADER + row * 16;
                let count = int(self.data, at + 12);
                if from_top < count {
                    return int(self.data, at + 8);
                }
                from_top -= count;
            }
            unreachable!()
        }
    }
}
impl Field<'_> {
    /// The colour of a mode 8 model at a block: the row of the material Java's `MixedMaterial.noiseIndex` draws for
    /// it, counting each row as many times as it occurs.
    fn noise_colour(&self, seed: i64, x: i32, y: i32, z: i32) -> i32 {
        let mut index = noise_index(seed, x, y, z, self.count);
        for row in 0..self.rows {
            let at = HEADER + row * 16;
            let occurrence = int(self.data, at + 12);
            if index < occurrence {
                return int(self.data, at + 8);
            }
            index -= occurrence;
        }
        unreachable!("the occurrences add up to the count")
    }

    /// The first row of a mode 7 model whose noise reaches its threshold at a block at or below its highest level, or
    /// the last row, in the Java order of operations.
    fn leveled_row(&self, worker: &Workspace, x: i32, y: i32, z: i32) -> usize {
        for (row, noise) in worker.noises.iter().enumerate() {
            let p = HEADER + row * 32;
            if z > int(self.data, p + 16) {
                continue;
            }
            let blob = float(self.data, p + 8);
            let mut threshold = float(self.data, p + 12);
            if int(self.data, p + 20) & 1 != 0 {
                threshold += z.wrapping_mul(z) as f32 / 65536.0;
            }
            let value = noise.get_perlin_noise_3d(
                (x as f32 / blob) as f64,
                (y as f32 / blob) as f64,
                (z as f32 / blob) as f64,
            );
            if value >= threshold {
                return row;
            }
        }
        self.rows - 1
    }

    /// The layer of the mesa terrain at a position, in the Java order of float operations: the surface height plus
    /// eight times the noise at four scales, truncated and wrapped around the layers.
    fn mesa_row(&self, worker: &Workspace, x: i32, y: i32, surface: f32) -> usize {
        let noise = &worker.noises[0];
        let sample = |index: usize| {
            let blob = float(self.data, 56 + index * 4);
            noise.get_perlin_noise_2d((x as f32 / blob) as f64, (y as f32 / blob) as f64)
        };
        let shift = sample(0) * 4.0 + sample(1) + sample(2) + sample(3) / 4.0 + 3.125;
        ((surface + shift * 8.0) as i32).rem_euclid(self.rows as i32) as usize
    }

    /// The colour of the first row whose noise exceeds its threshold at a block, or of the last row, in the second
    /// colour below the surface fade of the stone mix.
    fn cascade_colour(&self, worker: &Workspace, x: i32, y: i32, z: i32) -> i32 {
        let mut row = self.rows - 1;
        for (index, noise) in worker.noises.iter().enumerate() {
            let blob = float(self.data, 56 + index * 4);
            let value = noise.get_perlin_noise_3d(
                (x as f32 / blob) as f64,
                (y as f32 / blob) as f64,
                (z as f32 / blob) as f64,
            );
            if value as f64 > double(self.data, HEADER + index * 16) {
                row = index;
                break;
            }
        }
        let deep = int(self.data, 20) != 0
            && z < 0
            && (z < -4 || z < -stone_mix_fade_depth(worker.seed, x, y, z));
        int(self.data, HEADER + row * 16 + if deep { 12 } else { 8 })
    }

    /// The row a beach terrain picks at a block, in the Java order of operations: clay where the clay noise reaches
    /// its chance, otherwise sand or gravel where the two octaves of sand noise lie far enough above or below zero.
    fn beach_row(&self, worker: &Workspace, x: i32, y: i32, z: i32) -> usize {
        let (sand, clay) = (&worker.noises[0], &worker.noises[1]);
        let small = float(self.data, 60);
        let huge = float(self.data, 64);
        // The samples at the small scale share their coordinates, prepared once
        let xs = PerlinNoise::prepare_axis_3d((x as f32 / small) as f64);
        let ys = PerlinNoise::prepare_axis_3d((y as f32 / small) as f64);
        let zs = PerlinNoise::prepare_axis_3d((z as f32 / small) as f64);
        if clay.get_perlin_noise_3d_prepared(xs, ys, zs) >= float(self.data, 48) {
            return 0;
        }
        let mut noise = sand.get_perlin_noise_3d_prepared(
            PerlinNoise::prepare_axis_3d((x as f32 / huge) as f64),
            PerlinNoise::prepare_axis_3d((y as f32 / huge) as f64),
            zs,
        );
        noise += sand.get_perlin_noise_3d_prepared(xs, ys, zs) / 2.0;
        if noise >= float(self.data, 52) {
            1
        } else if -noise >= float(self.data, 56) {
            2
        } else {
            3
        }
    }
}

/// Whether the occurrences of the rows, at 12 in each row, are all positive and add up to `count`.
fn occurrences_add_up(data: &[u8], rows: usize, count: i32) -> bool {
    let mut total = 0_i64;
    for row in 0..rows {
        let occurrence = int(data, HEADER + row * 16 + 12);
        if occurrence <= 0 {
            return false;
        }
        total += i64::from(occurrence);
    }
    total == i64::from(count)
}

/// Java's `MixedMaterial.noiseIndex`: the material of a block drawn from a hash of its position, from 0 to `count`
/// exclusive.
fn noise_index(seed: i64, x: i32, y: i32, z: i32, count: i32) -> i32 {
    let mut hash = seed
        ^ i64::from(x).wrapping_mul(0x9E37_79B9_7F4A_7C15_u64 as i64)
        ^ i64::from(y).wrapping_mul(0xC2B2_AE3D_27D4_EB4F_u64 as i64)
        ^ i64::from(z).wrapping_mul(0x1656_67B1_9E37_79F9_u64 as i64);
    hash = (hash ^ ((hash as u64) >> 33) as i64).wrapping_mul(0xFF51_AFD7_ED55_8CCD_u64 as i64);
    hash = (hash ^ ((hash as u64) >> 33) as i64).wrapping_mul(0xC4CE_B9FE_1A85_EC53_u64 as i64);
    (hash ^ ((hash as u64) >> 33) as i64).rem_euclid(i64::from(count)) as i32
}

/// The size of a row of a model of the given mode.
fn row_size(mode: i32) -> usize {
    if mode == 7 {
        32
    } else {
        16
    }
}

/// How far below zero the stone mix keeps its surface materials at a block: 0 to 4, drawn from the position.
fn stone_mix_fade_depth(seed: i64, x: i32, y: i32, z: i32) -> i32 {
    let mut hash = seed
        ^ (x as i64).wrapping_mul(0x9E37_79B9_7F4A_7C15_u64 as i64)
        ^ (y as i64).wrapping_mul(0xC2B2_AE3D_27D4_EB4F_u64 as i64)
        ^ (z as i64).wrapping_mul(0x1656_67B1_9E37_79F9_u64 as i64);
    hash = (hash ^ ((hash as u64) >> 33) as i64).wrapping_mul(0xFF51_AFD7_ED55_8CCD_u64 as i64);
    hash = (hash ^ ((hash as u64) >> 33) as i64).wrapping_mul(0xC4CE_B9FE_1A85_EC53_u64 as i64);
    (hash ^ ((hash as u64) >> 33) as i64).rem_euclid(5) as i32
}

#[cfg(test)]
mod tests {
    use super::*;
    fn layers() -> Vec<u8> {
        let mut data = vec![0; HEADER + 32];
        for (p, v) in [
            (0, 0x31464d57),
            (4, 1),
            (8, 3),
            (12, 2),
            (16, 5),
            (20, 1),
            (68, 0x123456),
            (72, (HEADER + 32) as i32),
            (HEADER + 8, 0xaa0011),
            (HEADER + 12, 2),
            (HEADER + 24, 0x33bb44),
            (HEADER + 28, 3),
        ] {
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
        }
        data
    }
    #[test]
    fn layers_select_reversed_runs_repeat_and_respect_surface_anchor_air() {
        let data = layers();
        let field = Field::read(&data).unwrap();
        let mut w = Workspace::default();
        field.prepare(-17, &mut w);
        assert!(field.supports_domain(1.0e20));
        for (z, expected) in [
            (-1.0, 0xaa0011),
            (0.0, 0x33bb44),
            (2.0, 0x33bb44),
            (3.0, 0xaa0011),
            (5.0, 0x33bb44),
        ] {
            assert_eq!(field.colour(&w, -17, 11, z, 80, false), expected);
        }
        assert_eq!(field.colour(&w, 0, 0, 80.25, 3, true), 0x123456);
        assert_eq!(field.colour(&w, 0, 0, 80.25, 80, true), 0xaa0011);
    }
    #[test]
    fn mutation_order_and_row_priority_are_explicit() {
        let mut order = Vec::new();
        assert_eq!(
            blob_choice(4, |row| {
                order.push(row);
                (1.0, 0.0)
            }),
            0
        );
        assert_eq!(order, [2, 1, 0]);
        assert_eq!(blob_choice(4, |_| (-1.0, 0.0)), 3);
        assert_eq!(layered_index(-0.5, None, true, 0.0, 0.0, 0, 0, 5), 0);
        assert_eq!(
            layered_index(0.0, Some((1.0, 0)), true, 1.0, -1.0, 2, 3, 5),
            0
        );
    }
    #[test]
    fn workers_reuse_equal_shapes_and_release_historical_noise_storage() {
        let mut data = vec![0_u8; HEADER + 256 * 16];
        let size = data.len() as i32;
        for (p, value) in [
            (0, 0x31464d57_i32),
            (4, 1),
            (8, 2),
            (12, 256),
            (24, 1_f32.to_bits() as i32),
            (72, size),
        ] {
            data[p..p + 4].copy_from_slice(&value.to_le_bytes());
        }
        for row in 0..256 {
            data[HEADER + row * 16..HEADER + row * 16 + 4].copy_from_slice(&1_f32.to_le_bytes());
        }
        let large = Field::read(&data).unwrap();
        let mut worker = Workspace::default();
        large.prepare(1, &mut worker);
        assert_eq!(worker.noises.len(), 255);
        let pointer = worker.noises.as_ptr();
        large.prepare(2, &mut worker);
        assert_eq!(worker.noises.as_ptr(), pointer);
        data.truncate(HEADER + 32);
        let size = data.len() as i32;
        data[12..16].copy_from_slice(&2_i32.to_le_bytes());
        data[72..76].copy_from_slice(&size.to_le_bytes());
        Field::read(&data).unwrap().prepare(3, &mut worker);
        assert_eq!(worker.noises.len(), 1);
        Field::read(&layers()).unwrap().prepare(4, &mut worker);
        assert!(worker.noises.is_empty());
    }

    fn beach() -> Vec<u8> {
        let mut data = vec![0; HEADER + 64];
        for (p, v) in [
            (0, 0x31464d57),
            (4, 1),
            (8, 4),
            (12, 4),
            (72, (HEADER + 64) as i32),
        ] {
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
        }
        data[32..40].copy_from_slice(&26_796_036_i64.to_le_bytes());
        data[40..48].copy_from_slice(&161_603_308_i64.to_le_bytes());
        for (p, v) in [
            (48, 0.35_f32),
            (52, 0.12),
            (56, 0.08),
            (60, 16.411),
            (64, 131.101),
        ] {
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
        }
        for row in 0..4 {
            data[HEADER + row * 16 + 8..HEADER + row * 16 + 12]
                .copy_from_slice(&(0x100 + row as i32).to_le_bytes());
        }
        data
    }
    #[test]
    fn beach_rows_follow_the_clay_and_sand_noise() {
        let data = beach();
        let field = Field::read(&data).expect("valid beach model");
        assert_eq!(field.noise_count(), 2);
        let mut worker = Workspace::default();
        let seed = 4_224_455_121_i64;
        field.prepare(seed, &mut worker);
        let sand = PerlinNoise::new(seed + 26_796_036);
        let clay = PerlinNoise::new(seed + 161_603_308);
        let mut seen = [false; 4];
        for x in (-400..400).step_by(7) {
            for y in (-300..300).step_by(11) {
                let surface = 40.0 + ((x + y) & 63) as f32 * 0.6;
                let z = round(surface);
                let (xs, ys, zs) = (
                    (x as f32 / 16.411) as f64,
                    (y as f32 / 16.411) as f64,
                    (z as f32 / 16.411) as f64,
                );
                let expected = if clay.get_perlin_noise_3d(xs, ys, zs) >= 0.35 {
                    0
                } else {
                    let noise = sand.get_perlin_noise_3d(
                        (x as f32 / 131.101) as f64,
                        (y as f32 / 131.101) as f64,
                        zs,
                    ) + sand.get_perlin_noise_3d(xs, ys, zs) / 2.0;
                    if noise >= 0.12 {
                        1
                    } else if -noise >= 0.08 {
                        2
                    } else {
                        3
                    }
                };
                seen[expected] = true;
                assert_eq!(
                    field.colour(&worker, x, y, surface, z, false),
                    0x100 + expected as i32
                );
            }
        }
        assert_eq!(seen, [true; 4], "the samples should reach every row");
    }
    #[test]
    fn stone_mix_fade_depth_matches_java() {
        // Computed with the Java implementation in Terrain.STONE_MIX for seed 4224455121
        let positions = [
            (0, 0, -1),
            (17, -33, -2),
            (-1000, 250, -3),
            (123_456, -654_321, -4),
            (5, 5, -1),
            (-7, 99, -2),
            (40_000, 1, -3),
            (3, -3, -4),
        ];
        let expected = [4, 2, 4, 2, 1, 1, 4, 4];
        for ((x, y, z), depth) in positions.into_iter().zip(expected) {
            assert_eq!(
                stone_mix_fade_depth(4_224_455_121, x, y, z),
                depth,
                "{x},{y},{z}"
            );
        }
    }
    #[test]
    fn cascade_takes_the_first_noise_over_its_threshold_and_fades_below_zero() {
        let mut data = vec![0; HEADER + 3 * 16];
        for (p, v) in [
            (0, 0x31464d57),
            (4, 1),
            (8, 5),
            (12, 3),
            (20, 1),
            (72, (HEADER + 48) as i32),
        ] {
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
        }
        data[32..40].copy_from_slice(&145_827_825_i64.to_le_bytes());
        data[40..48].copy_from_slice(&59_606_124_i64.to_le_bytes());
        data[56..60].copy_from_slice(&16.411_f32.to_le_bytes());
        data[60..64].copy_from_slice(&4.099_f32.to_le_bytes());
        data[HEADER..HEADER + 8].copy_from_slice(&0.2_f64.to_le_bytes());
        data[HEADER + 16..HEADER + 24].copy_from_slice(&0.1_f64.to_le_bytes());
        for row in 0..3 {
            let p = HEADER + row * 16;
            data[p + 8..p + 12].copy_from_slice(&(0x100 + row as i32).to_le_bytes());
            data[p + 12..p + 16].copy_from_slice(&(0x200 + row as i32).to_le_bytes());
        }
        let field = Field::read(&data).expect("valid cascade model");
        assert_eq!(field.noise_count(), 2);
        let seed = 4_224_455_121_i64;
        let mut worker = Workspace::default();
        field.prepare(seed, &mut worker);
        let first = PerlinNoise::new(seed + 145_827_825);
        let second = PerlinNoise::new(seed + 59_606_124);
        let mut seen = [[false; 3]; 2];
        for x in (-300..300).step_by(13) {
            for y in (-200..200).step_by(9) {
                for z in [-9, -4, -3, -1, 0, 30] {
                    let sample = |noise: &PerlinNoise, blob: f32| {
                        noise.get_perlin_noise_3d(
                            (x as f32 / blob) as f64,
                            (y as f32 / blob) as f64,
                            (z as f32 / blob) as f64,
                        )
                    };
                    let row = if sample(&first, 16.411) as f64 > 0.2 {
                        0
                    } else if sample(&second, 4.099) as f64 > 0.1 {
                        1
                    } else {
                        2
                    };
                    let deep = z < 0 && (z < -4 || z < -stone_mix_fade_depth(seed, x, y, z));
                    seen[usize::from(deep)][row] = true;
                    let expected = if deep { 0x200 } else { 0x100 } + row as i32;
                    assert_eq!(field.colour(&worker, x, y, z as f32, z, false), expected);
                }
            }
        }
        assert_eq!(
            seen, [[true; 3]; 2],
            "the samples should reach every row above and below the fade"
        );
    }
    #[test]
    fn mesa_layers_follow_the_shifted_surface_height() {
        let mut data = vec![0; HEADER + 64 * 16];
        for (p, v) in [
            (0, 0x31464d57),
            (4, 1),
            (8, 6),
            (12, 64),
            (72, (HEADER + 64 * 16) as i32),
        ] {
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
        }
        data[32..40].copy_from_slice(&110_335_839_i64.to_le_bytes());
        let blobs = [524.309_f32, 131.101, 65.537, 16.411];
        for (index, blob) in blobs.iter().enumerate() {
            data[56 + index * 4..60 + index * 4].copy_from_slice(&blob.to_le_bytes());
        }
        for row in 0..64 {
            let p = HEADER + row * 16 + 8;
            data[p..p + 4].copy_from_slice(&(0x1000 + row as i32).to_le_bytes());
        }
        let field = Field::read(&data).expect("valid mesa model");
        assert_eq!(field.noise_count(), 1);
        let seed = -77_i64;
        let mut worker = Workspace::default();
        field.prepare(seed, &mut worker);
        let noise = PerlinNoise::new(seed + 110_335_839);
        for x in (-2000..2000).step_by(37) {
            for y in (-1500..1500).step_by(53) {
                let surface = -40.0 + ((x ^ y) & 255) as f32 * 0.7;
                let sample = |blob: f32| {
                    noise.get_perlin_noise_2d((x as f32 / blob) as f64, (y as f32 / blob) as f64)
                };
                let shift = sample(blobs[0]) * 4.0
                    + sample(blobs[1])
                    + sample(blobs[2])
                    + sample(blobs[3]) / 4.0
                    + 3.125;
                let layer = ((surface + shift * 8.0) as i32).rem_euclid(64);
                assert_eq!(
                    field.colour(&worker, x, y, surface, surface as i32, false),
                    0x1000 + layer
                );
            }
        }
        let mut malformed = data.clone();
        malformed[64..68].copy_from_slice(&0.0_f32.to_le_bytes());
        assert!(Field::read(&malformed).is_none());
    }
    #[test]
    fn leveled_rows_respect_their_levels_and_the_rising_lava_threshold() {
        // Three noises: one everywhere, one up to level 20, one with a threshold that rises with the height
        let rows = [
            (81_779_663_i64, 4.099_f32, 0.3_f32, i32::MAX, 0),
            (193_567_846, 16.411, 0.1, 20, 0),
            (62_452_072, 4.099, -0.2, 40, 1),
        ];
        let mut data = vec![0; HEADER + 4 * 32];
        for (p, v) in [
            (0, 0x31464d57),
            (4, 1),
            (8, 7),
            (12, 4),
            (72, (HEADER + 4 * 32) as i32),
        ] {
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
        }
        for (row, &(offset, blob, threshold, level, flags)) in rows.iter().enumerate() {
            let p = HEADER + row * 32;
            data[p..p + 8].copy_from_slice(&offset.to_le_bytes());
            data[p + 8..p + 12].copy_from_slice(&blob.to_le_bytes());
            data[p + 12..p + 16].copy_from_slice(&threshold.to_le_bytes());
            data[p + 16..p + 20].copy_from_slice(&level.to_le_bytes());
            data[p + 20..p + 24].copy_from_slice(&(flags as i32).to_le_bytes());
        }
        for row in 0..4 {
            let p = HEADER + row * 32 + 24;
            data[p..p + 4].copy_from_slice(&(0x300 + row as i32).to_le_bytes());
        }
        let field = Field::read(&data).expect("valid leveled model");
        assert_eq!(field.noise_count(), 3);
        let seed = 9_i64;
        let mut worker = Workspace::default();
        field.prepare(seed, &mut worker);
        let noises: Vec<_> = rows
            .iter()
            .map(|row| PerlinNoise::new(seed + row.0))
            .collect();
        let mut seen = [false; 4];
        for x in (-400..400).step_by(17) {
            for y in (-300..300).step_by(23) {
                for z in [-30, 0, 15, 20, 21, 39, 40, 41, 90] {
                    let mut expected = 3;
                    for (row, &(_, blob, threshold, level, flags)) in rows.iter().enumerate() {
                        if z > level {
                            continue;
                        }
                        let threshold = if flags == 1 {
                            threshold + (z * z) as f32 / 65536.0
                        } else {
                            threshold
                        };
                        let value = noises[row].get_perlin_noise_3d(
                            (x as f32 / blob) as f64,
                            (y as f32 / blob) as f64,
                            (z as f32 / blob) as f64,
                        );
                        if value >= threshold {
                            expected = row;
                            break;
                        }
                    }
                    seen[expected] = true;
                    assert_eq!(
                        field.colour(&worker, x, y, z as f32, z, false),
                        0x300 + expected as i32
                    );
                }
            }
        }
        assert_eq!(seen, [true; 4], "the samples should reach every row");
        let mut malformed = data.clone();
        malformed[HEADER + 20..HEADER + 24].copy_from_slice(&2_i32.to_le_bytes());
        assert!(Field::read(&malformed).is_none());
        assert!(Field::read(&data[..data.len() - 16]).is_none());
    }
    #[test]
    fn malformed_beach_models_are_rejected() {
        let valid = beach();
        assert!(Field::read(&valid).is_some());
        for (p, v) in [
            (12, 3_i32),
            (16, 1),
            (20, 1),
            (28, 1),
            (60, 0),
            (64, f32::NAN.to_bits() as i32),
        ] {
            let mut data = valid.clone();
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
            assert!(Field::read(&data).is_none(), "offset {p}");
        }
    }
    #[test]
    fn malformed_palette_and_selector_metadata_are_rejected() {
        let valid = layers();
        for (p, v) in [
            (16, 6_i32),
            (20, 2),
            (HEADER + 12, 0),
            (72, 1),
            (76, 1),
            (88, 1),
        ] {
            let mut data = valid.clone();
            data[p..p + 4].copy_from_slice(&v.to_le_bytes());
            assert!(Field::read(&data).is_none());
        }
    }
}
