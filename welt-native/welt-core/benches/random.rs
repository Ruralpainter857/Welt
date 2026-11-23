//! Criterion benchmarks of the `java.util.Random` generator.
//!
//! API under test:
//! `welt_core::rng::java_random::JavaRandom::new(seed: i64)`
//!   → `next_int() -> i32`, `next_int_bound(i32) -> i32`,
//!     `next_double() -> f64`, `next_gaussian() -> f64`.
//!
//! Run with:
//! `cargo bench --manifest-path welt-native/Cargo.toml -p welt-core --bench random`
//!
//! Method: the generator is an affine function, so without a barrier LLVM could fold
//! unrolled steps into a closed form and distort the measurement. Each draw therefore
//! goes through `black_box(&mut rng)`. The bounds 2, 256 and 100000 cover the three
//! paths of the Java `nextInt(bound)`: a trivial power of two, the `(bound - 1)` mask,
//! and rejection sampling for an arbitrary bound.

use criterion::{black_box, criterion_group, criterion_main, BenchmarkId, Criterion, Throughput};
use welt_core::rng::java_random::JavaRandom;

/// The seed of the golden samples (`java-random-golden.txt`).
const SEED: i64 = 0;
/// The length of the measured basic sequences.
const SEQ: u32 = 1000;

fn bench_java_random_new(c: &mut Criterion) {
    c.bench_function("java_random_new", |b| {
        b.iter(|| black_box(JavaRandom::new(black_box(SEED))));
    });
}

/// Basic sequences: next_int, next_double, next_gaussian (1000 draws).
fn bench_sequences(c: &mut Criterion) {
    let mut group = c.benchmark_group("java_random_seq");
    group.throughput(Throughput::Elements(SEQ as u64));

    {
        let mut rng = JavaRandom::new(SEED);
        group.bench_function("next_int_1000", |b| {
            b.iter(|| {
                let mut acc = 0i64;
                for _ in 0..SEQ {
                    acc = acc.wrapping_add(black_box(&mut rng).next_int() as i64);
                }
                black_box(acc)
            })
        });
    }

    {
        let mut rng = JavaRandom::new(SEED);
        group.bench_function("next_double_1000", |b| {
            b.iter(|| {
                let mut acc = 0.0f64;
                for _ in 0..SEQ {
                    acc += black_box(&mut rng).next_double();
                }
                black_box(acc)
            })
        });
    }

    {
        let mut rng = JavaRandom::new(SEED);
        group.bench_function("next_gaussian_1000", |b| {
            b.iter(|| {
                let mut acc = 0.0f64;
                for _ in 0..SEQ {
                    acc += black_box(&mut rng).next_gaussian();
                }
                black_box(acc)
            })
        });
    }

    group.finish();
}

/// `next_int_bound(bound)` along the three paths of the Java implementation:
/// bound = 2 (the smallest power of two), 256 (the mask of a 256 entry table) and
/// 100000 (rejection, the slow path, common in practice for weighted choices).
fn bench_next_int_bound(c: &mut Criterion) {
    let mut group = c.benchmark_group("java_random_next_int_bound");
    group.throughput(Throughput::Elements(SEQ as u64));
    for bound in [2i32, 256, 100_000] {
        let mut rng = JavaRandom::new(SEED);
        group.bench_with_input(BenchmarkId::new("seq1000", bound), &bound, |b, &bound| {
            b.iter(|| {
                let mut acc = 0i64;
                for _ in 0..SEQ {
                    acc = acc
                        .wrapping_add(black_box(&mut rng).next_int_bound(black_box(bound)) as i64);
                }
                black_box(acc)
            })
        });
    }
    group.finish();
}

/// A composite profile of scattering objects over a tile (such as vegetation): for
/// each of 128×128 cells, 1 `next_int_bound(16)` (species), 1 `next_double`
/// (probability of presence) and 2 `next_gaussian` (x and z offsets), 4 draws per cell.
fn bench_scatter_tile(c: &mut Criterion) {
    const CELLS: usize = 128 * 128;
    let mut rng = JavaRandom::new(SEED);
    let mut group = c.benchmark_group("java_random_scatter");
    group.throughput(Throughput::Elements((CELLS * 4) as u64));
    group.bench_function("tile_128x128", |b| {
        b.iter(|| {
            let mut acc = 0.0f64;
            for _ in 0..CELLS {
                acc += black_box(&mut rng).next_int_bound(16) as f64;
                acc *= black_box(&mut rng).next_double();
                acc += black_box(&mut rng).next_gaussian();
                acc += black_box(&mut rng).next_gaussian();
            }
            black_box(acc)
        })
    });
    group.finish();
}

criterion_group!(
    benches,
    bench_java_random_new,
    bench_sequences,
    bench_next_int_bound,
    bench_scatter_tile,
);
criterion_main!(benches);
