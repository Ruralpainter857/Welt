# Golden files

The files in this directory hold reference values produced by the real Java classes, against which the Rust ports
are checked bit for bit.

## 1. Principle

A golden file contains values **written by Java** from the **real classes**, never from a reimplementation:

- `org.pepsoft.util.PerlinNoise`, `FastPerlin`, `UnsafeRandom` and `RandomField`, loaded from
  `docs/welt/reference/Utils-2.2.0.jar` (the library WorldPainter uses in production);
- the JDK's `java.util.Random` (48-bit linear congruential generator).

The Rust parity tests in `welt-core` **read** the file, **repeat the same sequence of calls** on the port and
**compare the bits**.

**There is NO tolerance for noise and random numbers.** The comparison is on raw bits (`f32::to_bits()` against
`u32::from_str_radix(hex, 16)`), not `==` on floating point values, so NaN payloads are distinguished too. A single
difference fails the test. Any future kind that needs a tolerance must declare it explicitly in its registry entry
(section 4) and implement it in the test that reads the file.

## 2. Files

| File | Contents |
|---|---|
| `welt-native/golden/perlin-golden.txt` | PerlinNoise, FastPerlin and RandomField |
| `welt-native/golden/java-random-golden.txt` | `java.util.Random` |
| `welt-native/golden/java-random-edge.txt` | `java.util.Random` edge cases: extreme seeds, the rejection loop of `nextInt(bound)` |
| `docs/welt/golden-tools/VerifyGolden.java` | Standalone Java verifier: reads a golden file and replays it |
| `docs/welt/golden-tools/example-golden.txt` | A minimal example, also the test fixture of VerifyGolden |
| `docs/welt/golden-tools/DumpGoldenNoise.java` | Writes `perlin-golden.txt` |
| `docs/welt/golden-tools/DumpGoldenRandom.java` | Writes `java-random-golden.txt` |
| `docs/welt/golden-tools/DumpGoldenRandomEdge.java` | Writes `java-random-edge.txt` |
| `docs/welt/scripts/dump-goldens.ps1` | Compiles the tools, regenerates all golden files and verifies them |

Golden files are **never edited by hand**. Any change (more lines, new kinds, new seeds) means regenerating the whole
file (section 5) and verifying it with `VerifyGolden`.

## 3. Format, version 1

- UTF-8, with LF or CRLF line endings.
- **Headers and comments**: empty lines and lines whose first non blank character is `#` are ignored. Generators write
  at least one header line describing the file and the tool that wrote it.
- **One sample per line**, with columns separated by one or more spaces or tabs:

```
kind  seed  coord...  value
```

| Column | Rules |
|---|---|
| `kind` | An identifier from the registry (section 4), in lower case; readers accept any case. |
| `seed` | A **signed decimal** 64-bit integer (as Java's `Long.toString` writes it). |
| `coord...` | 0 to 5 numbers depending on the kind (signed decimal floating point or integers, parsed with `Double.parseDouble`, `Float.parseFloat` or `Integer.parseInt`). See section 4. |
| `value` | **Raw bits in hexadecimal**: `Float.floatToRawIntBits` (8 digits) for a float, `Double.doubleToRawDoubleBits` (16 digits) for a double, 8 digits for an int, 16 for a long, `0`/`1` for a boolean. Writers use lower case and zero padding; readers accept any case, any padding and a `0x` prefix. |
| exception | If the call must throw, `value` is `EX:<SimpleClassName>`, for instance `EX:IllegalArgumentException`. |

Example lines:

```
# perlin2d, seed 0, Float.floatToRawIntBits
perlin2d  0  0.0  0.0        bf800000
rand_next_int  0  0           25b56937
rand_next_double  0  0        3ff04b1e04b1e04b
```

## 4. Registry of kinds (version 1)

How samples are replayed:

- **Noise kinds**: each line is an **independent** call on a `PerlinNoise(seed)` instance (cached per seed by the
  verifier). The value is the `float` result as raw bits; for `perlin2d` and `perlin3d` that includes the
  `FACTOR_2D`/`FACTOR_3D` factor of `PerlinNoise`.
- **Random number kinds**: a **run** is a **contiguous** series of lines of the same `kind` and `seed`, with `index`
  strictly increasing `0, 1, 2, ...`. Each run starts from a **fresh** instance (`new Random(seed)` in Java,
  `JavaRandom::new(seed)` in Rust). Any change of kind or seed, or an index that does not follow on from the previous
  one, starts a new run, whose index must start at 0. Runs must be contiguous in the file: do NOT interleave two
  sequences of the same kind and seed.
- `rand_next_gaussian` is **inherently sequential** (Java keeps `haveNextNextGaussian` as internal state): its runs
  must be replayed completely and in order.

| kind | coords, in order | `value` is the bits of | Java reference |
|---|---|---|---|
| `perlin1d` | `x` | `Float.floatToRawIntBits(noise.getPerlinNoise(x))` | `PerlinNoise` (Utils 2.2.0) |
| `perlin2d` | `x y` | `...getPerlinNoise(x, y)` | the same |
| `perlin3d` | `x y z` | `...getPerlinNoise(x, y, z)` | the same |
| `promillage` | `p` (the seed is ignored and **must be 0**) | `...PerlinNoise.getLevelForPromillage(p)` (static) | the same |
| `fastperlin1d` | `x` | `Float.floatToRawIntBits(sampleResult(x))` | `FastPerlin` |
| `fastperlin2d` | `x y` | `...sampleResult(x, y)` | `FastPerlin` |
| `fastperlin3d` | `x y z` | `...sampleResult(x, y, z)` | `FastPerlin` |
| `randomfield2d` | `bits scale x y` | the `int` (8 hex digits) of `field.getValue(x, y)` | `RandomField(int bits, double scale, long seed)` |
| `randomfield3d` | `bits scale x y z` | the `int` of `getValue(x, y, z)` | the same |
| `rand_next_int` | `i` | the `int` (8 hex digits) of `nextInt()` | `java.util.Random` (JDK) |
| `rand_next_int_bound` | `i bound` | the `int` of `nextInt(bound)` | the same |
| `rand_next_double` | `i` | `Double.doubleToRawLongBits(nextDouble())` | the same |
| `rand_next_gaussian` | `i` | `Double.doubleToRawLongBits(nextGaussian())` | the same |
| `rand_next_long` | `i` | the `long` (16 hex digits) of `nextLong()` | the same |
| `rand_next_boolean` | `i` | `0`/`1` from `nextBoolean()` | the same |
| `rand_next_float` | `i` | `Float.floatToRawIntBits(nextFloat())` | the same |

`i` is the **zero based** index of the call within its run (the first coordinate of every random number kind);
`bound` is the argument of `nextInt(bound)` (the second coordinate); for `randomfield*`, `bits` and `scale` are the
constructor parameters of `RandomField(int bits, double scale, long seed)`. The random number files also use the
legacy names `nextInt`, `nextInt-bound-<n>`, `nextLong`, `nextDouble`, `nextGaussian`, `nextFloat`, `nextBoolean` and
`wpPattern`, which the readers accept.

`org.pepsoft.util.UnsafeRandom` is **package private** in Utils 2.2.0, so `VerifyGolden.java` cannot replay a golden
file of its own for it. It is covered **indirectly** by the `fastperlin*` kinds, since UnsafeRandom initialises the
permutation of FastPerlin. A direct golden file would need both its generator and a verifier to be declared in
`package org.pepsoft.util;` (the classes in the jar are not sealed).

### `rand_next_gaussian` does not depend on the JIT

Since JDK 17, `java.util.Random.nextGaussian()` calls `StrictMath.log` and `StrictMath.sqrt`, not `Math.log`, so the
JIT intrinsic of `Math.log` does not affect it. The generators and `VerifyGolden` work normally, with or without
`-Xint`. The Rust port uses the fdlibm logarithm and the IEEE-754 square root.

A new kind is added by updating this registry, its generator, its Rust test and `VerifyGolden` together.

## 5. Regenerating a golden file

Requirements: a JDK 17 or later (compile with `--release 17`) and `docs/welt/reference/Utils-2.2.0.jar`. The script
`docs/welt/scripts/dump-goldens.ps1` performs these steps for all files; by hand, from the repository root:

```pwsh
$jar   = "docs\welt\reference\Utils-2.2.0.jar"
$build = "$env:TEMP\welt-golden-classes"           # Never commit .class files
New-Item -ItemType Directory -Force -Path $build | Out-Null

# 1. Compile the generator (standalone, without Maven)
javac --release 17 -cp $jar -d $build docs\welt\golden-tools\DumpGoldenNoise.java
if ($LASTEXITCODE -ne 0) { throw "javac failed" }   # Output on stderr is not an error in itself

# 2. Generate the golden file
java -cp "$build;$jar" DumpGoldenNoise welt-native\golden\perlin-golden.txt   # ';' separates Windows classpaths

# 3. Verify the result; exit code 0 expected, differences are listed otherwise
javac --release 17 -cp $jar -d $build docs\welt\golden-tools\VerifyGolden.java
java -cp "$build;$jar" VerifyGolden welt-native\golden\perlin-golden.txt
if ($LASTEXITCODE -ne 0) { throw "VerifyGolden failed" }
```

Invariants:
- Generating the same file twice (same seeds and coordinates) must give the same result: noise and random numbers are
  deterministic, so a golden file that changes reveals a bug in its generator. Only the header line naming the Java
  version may differ.
- After regenerating, the Rust golden tests must pass: `cargo test --manifest-path welt-native\Cargo.toml`.

## 6. Use in Rust

In the unit tests of `welt-core` (such as `noise/perlin.rs` and `rng/java_random.rs`):

```rust
const GOLDEN: &str = include_str!("../../../golden/perlin-golden.txt");
// Parse: lines other than '#' and empty lines -> kind, seed: i64, coords: [f64; N], value: u32::from_str_radix(hex, 16)
// Compare: noise.get_perlin_noise_2d(x, y).to_bits() == expected   // NO tolerance
```

Parity pitfalls: `Math.fma` becomes `mul_add`, `(float)` casts become `as f32`, `i32` arithmetic wraps, `%` is signed,
`noiselevels.txt` must be parsed with the semantics of `Float.parseFloat` (without any normalisation), and the 48-bit
generator state is masked with `& ((1 << 48) - 1)`.

## 7. Reference example

`docs/welt/golden-tools/example-golden.txt` illustrates the format: 2D PerlinNoise with seed 0 on a 5×5 grid and
`java.util.Random` with seed 0, 20 × `nextInt`. To verify it:

```pwsh
java -cp "$build;$jar" VerifyGolden docs\welt\golden-tools\example-golden.txt
# Expected: "45 samples verified, 0 difference(s)" and "RESULT: OK (bit exact)", with exit code 0
```
