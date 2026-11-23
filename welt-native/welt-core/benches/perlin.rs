//! Criterion benchmarks of the Perlin noise.
//!
//! API under test:
//! `welt_core::noise::perlin::PerlinNoise::new(seed: i64)`
//!   → `get_perlin_noise_1d(f64) -> f32`, `get_perlin_noise_2d(f64, f64) -> f32`,
//!     `get_perlin_noise_3d(f64, f64, f64) -> f32`;
//! `welt_core::noise::perlin::get_level_for_promillage(f32) -> f32` (a free function).
//!
//! Run with:
//! `cargo bench --manifest-path welt-native/Cargo.toml -p welt-core --bench perlin`
//!
//! The sizes 128 and 1024 match the tile sizes of the JNI overhead benchmark, so that
//! Java and Rust can be compared on the same volumes. The 1024×1024 benchmark
//! (~10⁶ samples per iteration) is slow; criterion adjusts the number of samples.

use criterion::{black_box, criterion_group, criterion_main, BenchmarkId, Criterion, Throughput};
use welt_core::noise::perlin::{get_level_for_promillage, PerlinNoise};

/// The seed of the golden samples (`perlin-golden.txt`): the benchmarks and the parity
/// tests share their inputs, so that speed and accuracy refer to the same data.
const SEED: i64 = 0;

/// Construction cost: in Java the `LEVEL_FOR_PROMILLAGE` table (10001 floats) is
/// loaded once (static initialiser); this measures the cost in Rust and confirms
/// that it is NOT paid for every sample.
fn bench_perlin_new(c: &mut Criterion) {
    c.bench_function("perlin_new", |b| {
        b.iter(|| black_box(PerlinNoise::new(black_box(SEED))));
    });
}

/// 256 1D samples; the noise repeats beyond [0, 256) (see the Java PerlinNoise documentation).
fn bench_perlin_1d(c: &mut Criterion) {
    let noise = PerlinNoise::new(SEED);
    let coords: Vec<f64> = (0..256).map(|i| i as f64).collect();
    let mut group = c.benchmark_group("perlin_1d");
    group.throughput(Throughput::Elements(coords.len() as u64));
    group.bench_function("samples_256", |b| {
        b.iter(|| {
            let mut acc = 0.0f32;
            for &x in black_box(&coords) {
                acc += noise.get_perlin_noise_1d(x);
            }
            black_box(acc)
        })
    });
    group.finish();
}

/// An n×n grid covering [0, 256)² (the period of the noise).
fn grid_2d(n: usize) -> Vec<(f64, f64)> {
    let step = 256.0 / n as f64;
    let mut coords = Vec::with_capacity(n * n);
    for i in 0..n {
        for j in 0..n {
            coords.push((i as f64 * step, j as f64 * step));
        }
    }
    coords
}

/// 2D sampling of a tile, the hot path of generation and rendering (one value per cell).
fn bench_perlin_2d_tile(c: &mut Criterion) {
    let noise = PerlinNoise::new(SEED);
    let mut group = c.benchmark_group("perlin_2d_tile");
    for n in [128usize, 1024] {
        let coords = grid_2d(n);
        group.throughput(Throughput::Elements(coords.len() as u64));
        group.bench_with_input(
            BenchmarkId::new("grid", format!("{n}x{n}")),
            &coords,
            |b, coords| {
                b.iter(|| {
                    let mut acc = 0.0f32;
                    for &(x, y) in coords {
                        acc += noise.get_perlin_noise_2d(x, y);
                    }
                    black_box(acc)
                })
            },
        );
    }
    group.finish();
}

/// 3D sampling: 128×128 positions × 4 z levels (representative of volumetric
/// sampling of a tile, such as caves).
fn bench_perlin_3d(c: &mut Criterion) {
    let noise = PerlinNoise::new(SEED);
    let base = grid_2d(128);
    let mut coords = Vec::with_capacity(base.len() * 4);
    for &(x, y) in &base {
        for z in 0..4u32 {
            coords.push((x, y, z as f64));
        }
    }
    let mut group = c.benchmark_group("perlin_3d");
    group.throughput(Throughput::Elements(coords.len() as u64));
    group.bench_function("layers_128x128x4", |b| {
        b.iter(|| {
            let mut acc = 0.0f32;
            for &(x, y, z) in black_box(&coords) {
                acc += noise.get_perlin_noise_3d(x, y, z);
            }
            black_box(acc)
        })
    });
    group.finish();
}

/// `get_level_for_promillage`: both paths through the LEVEL_FOR_PROMILLAGE table,
/// exact integer indices (1001 values 0..=1000) and linear interpolation (steps of 0.5).
fn bench_promillage(c: &mut Criterion) {
    let integers: Vec<f32> = (0..=1000).map(|p| p as f32).collect();
    let fractional: Vec<f32> = (0..=2000).map(|i| i as f32 * 0.5).collect();
    let mut group = c.benchmark_group("promillage");
    group.throughput(Throughput::Elements(integers.len() as u64));
    group.bench_function("integer_1001", |b| {
        b.iter(|| {
            let mut acc = 0.0f32;
            for &p in black_box(&integers) {
                acc += get_level_for_promillage(p);
            }
            black_box(acc)
        })
    });
    group.throughput(Throughput::Elements(fractional.len() as u64));
    group.bench_function("interpolated_2001", |b| {
        b.iter(|| {
            let mut acc = 0.0f32;
            for &p in black_box(&fractional) {
                acc += get_level_for_promillage(p);
            }
            black_box(acc)
        })
    });
    group.finish();
}

criterion_group!(
    benches,
    bench_perlin_new,
    bench_perlin_1d,
    bench_perlin_2d_tile,
    bench_perlin_3d,
    bench_promillage,
);
criterion_main!(benches);
