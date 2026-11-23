//! A bit exact port of the 48-bit `java.util.Random` generator.
//!
//! The implementation is in [`java_random`]; [`JavaRandom`] is re-exported for
//! convenience (`welt_core::rng::JavaRandom`). The golden tests replay
//! `welt-native/golden/java-random-golden.txt` (and `-edge.txt`), produced by
//! `docs/welt/golden-tools/DumpGoldenRandom.java`, and compare every bit.

pub mod java_random;

pub use java_random::JavaRandom;
