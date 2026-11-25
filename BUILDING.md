# Building Welt

## UI dependencies

Welt uses [Modern Docking](https://github.com/andrewauclair/ModernDocking) 1.4.9 for its Swing tool panels. Maven resolves it from Maven Central; commercial JIDE docking JARs, evaluation downloads and licence keys are not required. The remaining checkbox-tree, tri-state and rotated-label widgets use the open source `jide-oss` 3.7.15 artifact from Maven Central.

Modern Docking layout data is stored separately from legacy JIDE layout data. Existing JIDE layouts remain in the configuration for recovery; they are not interpreted as Modern Docking XML. The first run uses the default arrangement until a Modern Docking arrangement is saved.

## Set up Maven toolchain
WorldPainter uses the [Maven toolchain framework](https://maven.apache.org/guides/mini/guide-using-toolchains.html) to find the JDK it needs. You need to follow the instructions on that page to configure a toolchain of type jdk and version 17 pointing to a Java 17 JDK. Note that it has not been tested whether WorldPainter will run correctly on older Java versions if you substitute a newer JDK for version 17, although in theory that should work.

## Build WorldPainter
Once all dependencies are installed and the toolchains set up you can build WorldPainter from the command line or using your favourite IDE by invoking the `install` goal on the `WorldPainter` module. There are some rudimentary tests, but they take a while to run and don't contribute much, so I recommend skipping them by adding `-DskipTests=true`.

## Run WorldPainter
Once it is built, you can run WorldPainter by invoking the `exec:exec` goal on the `WPGUI` module, or by running the main class: `org.pepsoft.worldpainter.Main`.

## Develop WorldPainter
For a few pointers, pitfalls and gotchas about developing WorldPainter, see [this page](https://www.worldpainter.net/trac/wiki/DevelopingWorldPainter).

## More details
For a more detailed description of the build process, see: https://www.worldpainter.net/doc/building.

## Building Welt with native acceleration
Welt adds an optional native (Rust) acceleration layer. To build with it, use the Maven profile `-Pnative`: it invokes `cargo build --release` (via exec-maven-plugin) and copies the resulting native library (e.g. `welt_core.dll`) into `WPCore/src/main/resources/natives/<os>-<arch>/`, after which the build proceeds normally.

Without `-Pnative`, nothing changes: the build remains 100% Java and WorldPainter behaves exactly as before, because every native path falls back silently to the Java code when the library is missing. With the library, the native paths that reproduce the Java results exactly and are faster are used by default; each section below names the property that switches its path off. `-Dwp.native.gen=false` switches off all generation and editing paths at once. Native export (`wp.native.export`), apart from Resources, and the remaining rendering paths behind `wp.native.render` stay opt-in; setting `wp.native.render=false` also switches off the native viewport and 3D view.

The native Resources exporter is used by default: it writes exactly the same chunks as Java and complete exports of the generated test world run 1.13 to 1.21 times faster, at the cost of about 5 MiB of extra heap. `-Dwp.native.export.resources=false` or `-Dwp.native.export=false` selects Java. Lattice cells whose Perlin noise provably cannot reach a material's threshold are skipped without sampling, which avoids about 60% of the samples. Within a cell the noise of a column is a linear blend of two lines, so each sample is first estimated from the sums already used for the bound and only computed exactly, in the Java order of operations, when the estimate lies within 0.001 of the threshold; the bound tables depend only on the column position and are shared by all materials sampled at the same scale. Together these cut the Resources phase of the generated test world from 2.3 to 1.6 seconds with byte-identical chunks. The scan then walks a column one lattice cell at a time: since the upper corners of a cell are the lower corners of the cell above it, each layer of corner sums serves two cells, and a cell that cannot reach the threshold is passed over as a whole. With the decision window of each material rounded outwards to single precision once, instead of comparing every estimate in double precision, this brings the noise scan of the generated test world from about 1.8 to about 1.0 seconds, still with byte-identical chunks, serial or on eight threads. The native Frost and fluid flow exporters and the other native export operations are not measurably faster and stay opt-in: `-Dwp.native.export=true` enables the general operations, and Frost and fluid flow additionally need `-Dwp.native.export.frost=true` or `-Dwp.native.export.fluidFlow=true`.

With `-Dwp.native.gen=true`, non-dithered terrain painting can filter and paint compact tile planes in a single native transaction. The automatic path selects cached built-in brushes with bounding-box areas of at least 32,768 cells; brush rectangles are bounded to 256 by 256 cells. `-Dwelt.native.filteredTerrain=false` disables it, while `true` also selects smaller supported footprints for comparison. Custom filters, custom tile/dimension behavior, dithering, removal and missing native symbols keep the Java path. The direct buffer is reused per worker and capped at 4 MiB; the measured speed gain currently comes with increased allocations and process memory.

Filtered bit, nibble and discrete layer painting and removal use the same worker buffer under the same size rule; `-Dwelt.native.filteredLayers=false` disables it and `true` also selects smaller strokes. Four complete strokes at radius 96 run 1.1 to 2.2 times faster with a height filter and 1.8 to 3.0 times faster with a slope filter, at the cost of about 1.2 MB of extra allocation per stroke. Strokes of radius 48 and below are as fast or faster in Java, which is why they keep it. It preserves the original distinction between rounded one-tile removal and truncated multi-tile removal, and replays unsupported unclamped values through Java. Terrain and numeric layers share the versioned WFPT protocol and one native entry point; the former terrain entry points remain compatible.

The same explicit flag also enables non-dithered filtered bit-layer painting and removal, for both block bits and bits shared by a chunk. Predicates reading the output layer use the same packed plane as the writes. Removing an absent bit layer preserves its absent storage and notification behavior; dithering retains the Java random stream. WFPT v3 declares the bit output type without adding a new JNI entry point.

Filtered discrete nibble/byte painting (including annotations and numbered biomes) also uses this explicit flag and shared transaction. WFPT v4 writes constant values independently of the terrain palette, preserving biome values through 255, adjacent annotation nibbles and the removal value captured by the paint constructor. Default writes to absent storage do not create a layer; invalid targets and dithering retain Java behavior.

Complete tile rendering uses the native viewport renderer by default; `-Dwelt.native.viewport=false` or `-Dwp.native.render=false` selects the Java renderer. One WVR transaction per tile composes constant surface material colours, compact transparent/pattern/Frost/ReadOnly overlays, indexed biomes/annotations, contours and both terrain/fluid lighting passes. Version 3 adds custom PaintRenderer snapshots and global pattern origins; versions 1 and 2 remain accepted by Rust. Version 2 introduced sparse live biome pattern tables and annotation palettes. Biome 0, automatic value 255, absent patterns, nonzero alpha half mixing and current custom pattern pixels preserve Java behavior. The renderer reuses a bounded direct buffer and prepares only terrain palettes encountered in the view. The Beaches and Bare Beaches terrains, which pick clay, sand, gravel or grass by noise at the rounded surface height, are described to Rust as a WMF1 model of their own (mode 4) and drawn there with the same Perlin samples; before, a single beach cell sent its whole tile back to Java, which in a generated world meant almost every tile along the water. All 25 tiles of the generated test world are now drawn natively, with pixels identical to Java's at every zoom and light direction. Rock, the stone mix (including its fade to tuff and deepslate just below zero) and the netherlike terrain, which take the first material whose noise exceeds its threshold, are described as WMF1 mode 5 in the same way, so the stone mix that the default theme puts on every slope no longer sends tiles back to Java either (`NoiseTerrainViewportParityTest`). The mesa, which picks one of 64 layers by its surface height shifted by two dimensional noise at four scales, is WMF1 mode 6; its layers are drawn from the seed of the dimension, so its model is made, and kept, for that seed, from the same method the terrain uses. The dirt path, whose surface material only depends on the platform, is drawn as a constant colour. The resources terrain, which takes the first of ten deposits whose noise reaches its chance at or below its highest level (lava with a chance that rises with the square of the height), or stone, is WMF1 mode 7, whose rows are 32 bytes. The deprecated Snow on Rock, still found in old worlds, shows the same stone and cobblestone at the surface as rock, from the same noise, and is drawn with its model, so every stock terrain is now drawn natively. Tunnel layers are drawn natively as well: their paint is mixed into the terrain in full where the tunnels break the surface, at a quarter where they cannot exist and at five eighths where they stay below the surface, decided per cell from the terrain height and the floor and roof modes and levels, which the frame carries ahead of the paint (plane kind 8, `TunnelViewportParityTest`); a floor that follows another dimension still leaves the tile to Java. Building the frame plans each terrain once per tile rather than once per cell, writes the water levels a row at a time and rounds the render heights from the stored 1/256ths in integer arithmetic (exactly as `Math.round` would for every height a tile can hold, checked by `TileRenderDataTest`); a native redraw of the generated test world at full zoom went from about 517 to 456 microseconds per tile, and the Java renderer, which shares the height snapshot, from about 548 to 517. In Rust, the tests for missing blocks and for an intersection are skipped for every pixel of the many tiles that have neither, only the cells of terrains with a noise model have their surface heights validated (they are the only ones that read them), and the two beach noise samples at the same point share their prepared coordinates; that brings the native redraw down to about 310 microseconds per tile, about 40% faster than the Java renderer, with identical pixels. Zoomed out, the sampled heights, water levels and terrains of a tile are assembled in reused arrays of the rendering thread and copied into the frame at once, with the same integer rounding; at a zoom of 1:2 that took the native redraw of the generated test world from about 182 to about 150 microseconds per tile, level with the Java renderer, while further out the native renderer stays about twice as fast. The models depend only on the default colour scheme and the constants of the terrains, which those terrains now share with the renderer, and are built once. Exact pixel parity and complete viewport timing are covered by `ViewportRenderParityTest` and `TileViewportBenchmark compare-fused`. Custom terrain/material calculations, unsupported renderers, biome patterns smaller than 16 by 16, custom providers/schemes, zoom outside -7 through 0, hidden terrain and ceiling/tunnel intersections retain the existing Java path.

`TileViewportBenchmark` also accepts `-Dwelt.benchmark.viewportIndexed=true` to include numbered biomes, automatic biome value 255 and annotations in its complete viewport fixture. Use the `java` mode for the baseline and `compare-fused` for warmed alternating complete redraws with exact pixel comparison. Native benchmark modes require every tile redraw to execute through Rust, preventing partial Java fallback from being reported as a full native result.

On Windows, `tools/build-welt.ps1 -Native` builds the native libraries and WorldPainter in one step (add `-RustToolchain <toolchain>` to select a Rust toolchain), and `docs/welt/scripts/rebuild-native.ps1` rebuilds and copies only the native libraries. The golden files that the native parity tests use are described in `welt-native/golden/README.md`.

Height-map editor previews are rendered natively by default (`-Dwelt.native.heightMapPreview=false` selects Java). The provider reuses the generation program compiler and evaluates a whole 128 by 128 tile in one Rust call, including sampled grids when zooming out. Grey conversion and Graphics2D remain in Java, preserving TYPE_BYTE_GRAY colour-space conversion and clipping. Buffers belong to each rendering worker, and the program is prepared from current map settings each time. Unsupported map types/programs and coordinates outside the exact float/integer domain retain Java. `HeightMapPreviewParityTest` covers complete image parity and `HeightMapPreviewBenchmark compare` measures alternating full viewport redraws; add `-Dwelt.benchmark.previewZoom=-3` for a zoomed fixture.

Normal-zoom slope previews also evaluate the base-map program and slope together inside Rust, sharing a one-cell halo and returning only final slope values. Zoomed slope previews retain Java unless `-Dwelt.native.slopePreviewZoom=true` explicitly selects the experimental sparse-neighborhood path, which measured slower on the complete preview fixture. Add `-Dwelt.benchmark.previewSlope=true` to the preview benchmark; native benchmark modes force that experimental override so slower Rust results cannot be hidden behind Java fallback. The existing height-map JNI entry point shares its validation/program decoder with the new slope entry point.

Transforming height-map previews evaluate affine coordinates and the complete supported base-map program in the same Rust call. Coordinate arrays remain in reusable Rust worker storage; Java sends the six matrix coefficients and receives final heights. Integer-only translation, float rounding and affine operation order follow the original map. Nonfinite transforms, unsupported base programs and inexact integer translation retain Java. Add `-Dwelt.benchmark.previewTransform=true` to measure complete transformed redraws. Pixel comparisons cover translation, scale, rotation, zoom, live map changes and concurrent workers; Perlin/FastNoiseLite heights also match before raster quantisation. The existing smooth banded cosine kernel has a separately tested numeric tolerance of `2e-15` on the unit-height fixture. The complete transformed fixture measured approximately 1.2 to 1.3 times faster in paired warmed runs, with higher process memory, so it remains behind the explicit preview flag.

Displacement previews evaluate angle, distance, displaced coordinates and the complete supported source program inside one Rust call. The three program boundaries are sent together; intermediate planes stay in reusable Rust worker buffers. Regular control grids use prepared Perlin axes, including sampled grids when zooming out; irregular source coordinates retain the point evaluator. Nonfinite displacements, unsupported programs and combined programs exceeding 64 nodes retain Java. Use `-Dwelt.benchmark.previewDisplacement=true` with mode `compare` for alternating full redraw measurements and exact pixel comparisons. The tested fixture measured approximately 1.14 times faster at normal and reduced zoom, with unchanged measured Java allocation but higher process memory. This path uses the existing explicit height-map preview flag.

Custom colour and texture layer overlays also use the complete viewport transaction. The frame carries the renderer snapshot's RGB channels, float alpha and opacity, preserving premultiplied image decoding, Java float operation order and rounding, negative global coordinates and layer priority. Supported BIT, BIT_PER_CHUNK and NIBBLE paints share the existing packed planes. A paint snapshot is limited to 65536 cells and the complete frame remains bounded at 4 MiB; unsupported renderers or dimensions use Java. Use `-Dwelt.benchmark.viewportCustomPaint=true -Dwelt.benchmark.viewportWarmups=20` with `TileViewportBenchmark compare-fused` to compare full redraws. Warmups are configurable from 5 to 100; the benchmark still requires every tile to execute natively. The fixture showed a gain on complete redraws, but higher Java allocation and direct-buffer reservation, with variable process memory; the viewport path remains explicitly enabled.
Viewport benchmark geometry is configurable with `-Dwelt.benchmark.viewportZoom=-2 -Dwelt.benchmark.viewportSide=8` (zoom -7 through 0, side 1 through 16). The fixture displays every selected tile at its actual zoomed size and uses matching image offsets; defaults retain the original 16-tile 512 by 512 view. Combine with custom paint or indexed flags to profile complete zoomed Java redraws. Native comparison requires every tile to run through Rust, so unsupported fixtures cannot report Java fallback as native work. WVR version 4 supports zoom -1 through -7 using only displayed cells and their immediate physical neighbors. Packed overlay planes are sampled under a single tile lock per plane; chunk masks retain their original coordinates. Heights, fluids, overlays and shading share one reusable buffer and one JNI call per tile. A native failure restores the complete Java snapshot before fallback. Existing WVR versions remain accepted.

The 64-tile custom-paint zoom fixture measured complete redraw gains of approximately 1.5, 2.1 and 4.4 times at zoom -1, -2 and -3 in warmed alternating trials, with exact pixels. Separate-process trials also measured higher allocations and peak working set, so this is a speed improvement for the tested views, not a memory reduction or a whole-application gain.

For the imported-height-map preview baseline, use `-Dwelt.benchmark.previewBitmap=true -Dwelt.benchmark.previewWarmups=20` with `HeightMapPreviewBenchmark java`. This fixture composes a 16-bit bitmap, bicubic interpolation and an affine transform; `-Dwelt.benchmark.previewBitmapRepeat=false` selects extended image edges. Use `compare` for alternating complete redraws with exact pixel comparisons and mandatory native tile counts. Preview warmups are configurable from 5 to 100 and successful native tile counts scale accordingly; existing default fixtures are unchanged.

Affine previews over bicubic bitmap height maps now read live source patches in grouped rows and transform/interpolate them inside one Rust call per tile. The direct frame, patch and row storage are reused per worker; Catmull-Rom and float coordinate semantics reuse the import and affine kernels. Supported finite image samples include unsigned 8/16/32-bit and float/double sources. Integer-only translations, oversized patches (over 262144 cells), incompatible replaced bitmap dimensions, nonfinite samples/transforms and inexact coordinates retain Java. Large zoom footprints may therefore fall back. This path shares the explicit generation/height-map preview flags. Complete tested redraws measured roughly 2.1..2.4 times faster; allocations increased, and process memory improved for repeated images but increased for extended edges. `BitmapPreviewParityTest` checks unquantised height bits; GUI preview tests cover actual pixels and live changes.

Bitmap-based world creation runs natively by default; `-Dwelt.native.bitmapGeneration=false` (or `-Dwp.native.gen=false`) selects the Java path. WHIM version 3 shares live bitmap sampling, bicubic/affine evaluation, height quantisation, water, terrain and ordered SimpleTheme layer application inside one existing import transaction per tile. Java applies the final packed planes through the normal tile edit mechanisms; empty tile arrays and duplicate initial heights are not copied. Worker buffers are bounded and reused. Factory subclasses, custom themes/raster callbacks, lava factories, incompatible replaced bitmap extents and unsupported/oversized source windows retain Java. Use `BitmapWorldCreationBenchmark compare` with `-Dwelt.benchmark.creationWarmups=20`; `-Dwelt.benchmark.creationSide=8` selects 64 tiles instead of the default 16 (even values 2..16). Native modes reject any tile fallback. Complete measured creation gains were approximately 1.5..1.9 times across 16/64-tile fixtures, with higher allocation and overlapping process-memory ranges. Parallel speed is not established.
Procedural world creation can use `-Dwp.native.gen=true -Dwelt.native.proceduralGeneration=true`. WHIM version 4 embeds a bounded WTGP v1 program compiled from current map settings. Perlin/FastNoiseLite trees, arithmetic/shape programs, affine transforms, slope and displacement use the existing Rust kernels; intermediate planes stay in reusable Rust worker storage. Source evaluation, height quantisation, water and SimpleTheme share one JNI call per tile and the existing grouped tile application. Unsupported nested maps, coordinate domains, custom themes and factories retain Java. A transform directly wrapping a displacement map is also compiled as one complete source: affine coordinates, both displacement controls and final samples stay in the same Rust worker buffers (WTGP mode 5). Translation-only wrappers retain the regular-grid control path. Nested unsupported wrappers retain Java. The immutable program contains at most 64 nodes and is copied before theme preparation can invoke custom filters. The shared stochastic theme stream remains protected; concurrent correctness tests do not establish parallel speed.

Select `-Dwelt.benchmark.creationSource=noise|fnl|affine|slope|displacement|affine-displacement` with `BitmapWorldCreationBenchmark compare` for complete creation measurements. On the tested slope fixtures, 16/64-tile creation improved by approximately 7.9/5.9 times, with exact tile fields and random-stream parity. Other source variants were near parity or slower in the measured series, and Java allocations increased by roughly 7 KiB per tile. This experimental flag remains off by default and these measurements are not export gains or a general memory improvement. `-Dwelt.native.generationProfile=true` enables per-worker preparation/native/application timing; `HeightMapTileFactory.nativeGenerationProfile()` returns cumulative successful-call totals. Keep profiling disabled for headline timing measurements. The transformed-displacement fixture measured about 1.10 times at 16 tiles and 1.01 times at 64 tiles, with higher Java allocation and process memory; this source extension remains experimental, not a demonstrated general speed or memory improvement.
Advanced-theme world creation runs natively by default (`-Dwelt.native.fancyGeneration=false` selects the Java path); add `-Dwp.native.gen.ninePatch=true` for the standard continent/mountain factory. WHIM version 5 snapshots five bounded source programs (height neighborhood, temperature, humidity, forest and local climate perturbation) and runs them with the complete FancyTheme in one existing JNI transaction per tile. Quantised heights, absolute water, terrain and packed layer planes return through the normal grouped tile edit mechanisms. Neighborhoods include the original five-block border and remain unquantised for slope/shoreline decisions. The standard maximum of continent and displaced mountains preserves operand order in Rust. The existing FancyTheme kernel also now follows Java's steep-slope forest exclusion and lazy shoreline branch. Custom themes/maps, distinct factory/theme height maps, lava factories, disabled batching and unsupported domains retain Java.

Use `FancyWorldCreationBenchmark compare`, `-Dwelt.benchmark.creationWarmups=20`, and `-Dwelt.benchmark.fancySource=stock|noise`; `-Dwelt.benchmark.creationSide=8` selects 64 tiles. The fixture pins the effective seed of the otherwise random local climate perturbation so separate JVMs produce the same world; production behavior is unchanged. The measured 16/64-tile standard factory gains were about 1.8 times, versus about 2.8 times for the noise-only height source. These are creation-chain measurements, excluding fixture construction and image/display setup, not Minecraft export gains. Java allocation increased slightly and there is no demonstrated general memory reduction. Two-worker tests establish independent-buffer parity, not parallel speed.

## Complete nibble-layer brush lines

With the native generation backend enabled (`-Dwp.native.gen=true`), validated slow-mode lines drawn with ordinary `NibbleLayerPaint` now use the complete WSTP v1 tile transaction by default. `-Dwelt.native.lineStroke=false` restores the previous path. Fast-mode lines keep their existing behavior. The adapter supports stock cached symmetric brushes, bitmap brushes and cached rotated brushes, without a filter. Custom callback brushes, unsupported dimensions/tiles, excessive bounds, invalid strengths and missing JNI libraries retain the existing painter.

Java samples the current brush once per complete line. Rust rasterizes the same centers and applies every overlapping impression to the reused packed layer plane, with one JNI call per existing destination tile. No intermediate line-coordinate or block-value arrays return to Java. Nibble targets reuse the existing exact Java-rounding implementation, including the different rounded/truncated erase rules for single-tile and boundary-crossing impressions. Radius-zero strokes preserve brush-level application and unconditional removal notifications for allocated layers. Grouped tile application retains layer presence, copy-on-write, dirty notifications, undo and redo. Worker buffers are bounded and reusable; frame version and lengths are validated before mutations. A replay after a rejected or unavailable native entry is safe because these supported edits are monotone and idempotent.

`LineStrokeBenchmark compare` measures eight complete lines against Java. `compare-existing` uses the previous native line-centers/individual-impression path as the reference. Use `-Dwelt.benchmark.strokeRadius=3|16` and `-Dwelt.benchmark.strokeWarmups=20`; each series uses nine alternating measured pairs and compares the complete layer output. Standalone `java`, `rust` and `previous` modes permit separate-process peak-memory measurements. Fixture creation and GUI redraw are outside the measured stroke; brush sampling, JNI, grouped application and event release are included. These are editor stroke measurements, not export gains or an application-wide speed ratio.

On the measured radius-16/radius-3 fixtures, complete strokes improved by about 4.37/3.77 times versus Java and 1.35/2.79 times versus the previous native impression-by-impression path. JVM warmup, alternating trials and complete-layer parity were required. Ratios vary across trials. Java heap allocation decreased versus the previous native path but increased slightly versus Java alone; the final radius-16 independent-process series measured roughly 115–120 MiB peak for the new path versus 138–146 MiB for the previous native path. These peaks include the JVM and native memory and do not establish lower retained world memory or an application-wide memory reduction.

Complete terrain and binary-layer brush lines now share WSTP v2 with the existing nibble transaction. With `-Dwp.native.gen=true`, automatic selection batches cached, unfiltered brushes whose footprint is at least 1,089 cells and whose footprint times line centres is at least 500,000. Smaller strokes retain the existing painter: measured radius-three lines were slower through the new buffer. `-Dwelt.native.lineSetStroke=true` forces supported sizes for comparison; `false` disables the extension. Terrain application, block-bit and chunk-bit application/removal use one JNI call per destination tile and worker-local buffers capped at 1 MiB. Terrain removal, callbacks, filters, immediate events, custom dimensions/tiles and invalid inputs retain Java.

Dithered constant paints prepare one compact selection with the original Java random stream, including draws over missing tiles and the original short-circuit threshold. Rust applies it once to each tile. A rejected older native ABI reuses that selection through Java, avoiding random replay. Tile application preserves copy-on-write, undo and layer presence. WSTP v1 remains compatible. `LineSetStrokeParityTest` and `LineSetStrokeFallbackTest` cover these paths; `LineSetStrokeBenchmark compare` and `compare-existing` alternate complete eight-line operations after twenty warmups. Select terrain, bit or chunk-bit with `-Dwelt.benchmark.strokePaint=terrain|bit|chunk-bit`, dithering with `-Dwelt.benchmark.strokeDither=true` and radius with `-Dwelt.benchmark.strokeRadius=16`.

On the measured radius-sixteen fixture, complete lines improved approximately 2.0x for terrain and 2.5x for binary layers over Java, or 1.2–1.4x with dithering. These are brush-line results, not application-wide or export gains. Sampled process peaks were similar for terrain (116–117 MiB native versus 117–120 MiB Java), slightly higher for dithered bits (115–116 versus 113–114 MiB); allocations increased about 5 KiB per eight-line operation. No general memory saving is established. Full GUI Maven packaging remains subject to the existing JIDE dependency limitation; the actual painter and parity fixtures were compiled and run against Core with the release native library.

WSTP v3 extends the same complete-line transaction to discrete nibble and byte paints, including annotations and numbered biomes. It preserves the paint's captured removal target independently of the layer's current default, biome value 255, absent default storage, adjacent nibble values and allocated-layer notifications. Dithering keeps the Java random stream and the same prepared-mask fallback after native rejection. The existing size heuristic, `welt.native.lineSetStroke` override and unsupported-case Java fallback apply without another JNI entry point. The benchmark also accepts `-Dwelt.benchmark.strokePaint=biome` or `annotations`. `DiscreteLineStrokeParityTest` adds mutable custom defaults, absent and allocated layers, both directions and undo/redo to the actual painter checks.

Final alternating complete eight-line measurements for radius-sixteen discrete paints gave about 2.5x for biomes and 2.6x for annotations over Java, about 1.6x with dithering. These are editor stroke gains. Native allocations increased roughly 5 KiB per eight-line operation; sampled process peaks ranged from similar to roughly 8 MiB above Java. No memory saving is claimed.

Region-file opening now reads the complete offset/timestamp tables with a grouped channel read and decodes them in one Rust call per region. `welt.native.regionHeader` defaults to true; false restores the original unit reads for comparison. A reusable direct buffer uses at most 8 KiB per worker. Missing native symbols use grouped Java decoding; `-Dwelt.native.regionHeaderKernel=false` selects that control directly. Truncated input replays the original reader, preserving errors from invalid offsets encountered before EOF. File bytes, sector allocation and timestamps keep the existing MCA/MCR format; the buffer address is borrowed only during JNI.

`MapImportBenchmark compare` measures complete disk-backed imports after warmups with alternating Java/Rust order and full output checking. Use `compare-grouped` for grouped-Java attribution, `-Dwelt.benchmark.importSide=8` for 64 chunks, `-Dwelt.benchmark.importWorkers=1` or 4 for fixed worker counts, and `-Dwelt.benchmark.importReadOnly=MAN_MADE` or another ReadOnlyOption. Optional `-Dwelt.profile.mapImport=true` records NBT decoding, chunk construction, surface recognition, tile writes and biome work. Worker durations are summed and are not multithreaded wall time; decoding allocation totals exclude native/direct memory. The harness lives in Core and has no compile-time logging implementation dependency. This optimises region access used by import; it does not port surface classification or the entire Minecraft importer to Rust.

Final alternating complete-import measurements against the original scalar region reader were approximately 3.2x for 64 chunks, 1.7x for 256 and 1.2x for 1024 with one worker, and 3.9x for 64 chunks with four workers. Grouped Java reading performed similarly to the Rust decoder: the gain comes from grouped file access. These are current-Welt importer fixtures, not general export or application gains. Process-memory peaks overlap or increase; no memory saving is established. Six new Java parity tests and 176 release Rust tests pass, and the Core Maven build succeeds.

Chunk loading and Minecraft import now index complete decompressed NBT trees with one JNI invocation per NBT stream, not per tag or block. `welt.native.chunkNbt` defaults to true; false restores streaming JNBT. `welt.native.chunkNbtKernel=false` isolates whole-stream buffering with Java decoding. Worker-local Java/native buffers are reused; the input is copied once into Rust without retaining or pinning JVM arrays. A versioned preorder directory references unmodified UTF-8, floating-point and array payloads. Java reconstructs the existing JNBT types using grouped primitive-array reads. Limits of 4 MiB, 8192 nodes and depth 128 preserve Java fallback; missing symbols/rejected trees reuse buffered bytes, while capture failures or oversize input replay the original stream reader. Custom materials, sidecar tags and version-specific chunk construction retain their existing providers.

`MapImportBenchmark compare-nbt` alternates complete imports with grouped region headers in both modes; `compare-nbt-grouped` isolates the native tree index from buffered JNBT. Standalone modes are `nbt-java`, `nbt-rust` and `nbt-grouped`. Native modes require a successful NBT index for every fixture chunk and equivalent complete world output. On the tested fixtures, complete import improved about 1.4x for 64 chunks and 1.7x for 256/1024 with one worker, and 1.3x for 256 with four workers. Against already-buffered Java NBT the additional gain was about 12%. These gains are relative to the preceding Welt import path, not untouched upstream or export, and must not be multiplied with separately measured milestones. Warmed one-worker allocated bytes decreased approximately 1.9%; process-memory peaks overlap or increase, so no general RAM saving is claimed. Eleven Java parity tests, 180 release Rust tests, Clippy and the Core Maven build pass. Chunk construction, surface classification and compression still run in Java.

The grouped height/theme brush frame now supports themed flatten, raise-only flatten and lower-only flatten. WHTB v2 extends the existing layout; height raise/lower keep v1 compatibility. Older libraries reject the extension before editing or advancing theme RNG, preserving frontend fallback. Height quantisation, unchanged full-flatten theme application, conditional comparisons, layer order and global random draws remain exact. The actual Flatten frontend uses one native call across all intersecting tiles before applying ordered planes through normal edit/undo/event mechanisms. Existing filter/factory/theme fallback and the minimum 16384-cell footprint remain; smaller brushes keep their previous path.

`ThemedFlattenBrushBenchmark compare` and `compare-existing` measure complete eight-stroke operations with full plane/RNG checks, alternating order and twenty warmups. Select radius with `-Dwelt.benchmark.flattenRadius=64` or 127. Measured gains were about 1.6–1.8x over scalar Java and 1.5–1.7x over the predecessor's height-buffer/native-kernel/Java-theme path. These are editor brush results. Allocations increased about 70 KiB per eight strokes; process peaks overlap at radius 64 and were lower for native at radius 127 on the fixture, without a general application-memory claim. Thirteen Java parity tests, 181 release Rust tests, Clippy and the Core Maven build pass. The added headless GUI pipeline test remains unexecuted because clean GUI compilation lacks existing JIDE/dynmap dependencies; full GUI packaging is not confirmed. `HeightBrushAccess.completedThemedCalls()` counts successful grouped native transactions.

The same grouped brush transaction now supports smoothing with SimpleTheme (WHTB v3, mode 5). Java copies only the five-cell external border; interior heights already reside in the shared packed tile planes. Rust captures an immutable neighbourhood in reusable worker storage, sums samples in the original X/Y float order, quantises heights and applies terrain/layers with the original global theme random stream. One JNI invocation covers the entire supported stroke, followed by normal ordered tile application. Filters, custom factories/themes/tiles, unsupported coordinates and small footprints retain the existing path. The existing GUI radius limit (122) is unchanged; old native libraries reject v3 before mutation and preserve frontend fallback.

Use `ThemedSmoothBrushBenchmark compare` or `compare-existing` with `-Dwelt.benchmark.smoothThemeRadius=64|122`, twenty warmups and nine alternating trials. Each measured operation includes eight strokes, force preparation, buffer work, smoothing, theme application and events, with full plane/random-state checking. Measured median paired gains were about 1.2x/1.4x over scalar Java and 1.3x/1.4x over the predecessor's native-height/Java-theme path. Trial ratios varied, including individual slowdowns; these are fixture-specific editor results, not export or application-wide gains. Warmed Java allocation increased about 70 KiB per eight strokes. No general memory improvement is claimed. Seventeen Java parity tests and 183 release Rust tests pass; Core builds successfully. Clippy library checks pass with existing-code allowances; all-target checks still flag older test code. The actual GUI pipeline parity test is provided but remains unexecuted under the existing JIDE/dynmap dependency limitation.

Filtered unthemed height and flatten brushes now share the existing filter/packed-paint transaction (WFPT v5). A 192-byte header adds height mode, adjustment/target, clamps, minimum height and storage kind. Each tile appends X-major raw-height output and a mutation mask. Rust traverses global X/Y order, evaluates filters against live compact planes, quantises each write and refreshes all intersecting height halos before the next filter decision. This preserves evolving slope decisions across neighboring tiles. One JNI invocation covers the complete supported stroke; Java applies masked heights through the standard edit/undo/event path. The Height and Flatten frontends use this path for compiled standard filters, no theme, and footprints of at least 16384 cells. Theme combinations, smaller brushes, custom filters/types, oversized buffers and unsupported coordinates retain the original path.

Use `FilteredHeightBrushBenchmark compare` with twenty warmups and nine alternating trials; radius is selected with `-Dwelt.benchmark.filteredHeightRadius=64|127`. Each operation includes eight strokes, force preparation, source snapshots, filtering, edits and events, compares all tile planes, requires eight grouped calls and asserts actual height changes. `-Dwelt.benchmark.filteredHeightMode=2|3|4` selects full/raise-only/lower-only flatten (alternating targets). Complete measured gains were about 2.4–2.7x for filtered raise/lower and 2.9–3.2x for the three flatten modes on these fixtures. These are editor brush results, not export or application-wide gains. Java allocation increased approximately 6–10 KiB per eight strokes; sampled native-process peaks increased on the height fixtures, so there is no memory-saving claim. Twenty Core Java parity tests and 185 release Rust tests pass; JNI checks and Clippy library checks pass with the existing-code allowances. Actual GUI pipeline tests are provided but remain unexecuted under the existing JIDE/dynmap dependency limitation; full GUI packaging is not confirmed.

## Actual GUI brush pipeline tests

The `welt-brush-tests` Maven profile runs the actual frontend pipeline parity tests with Core's freshly compiled test fixtures on the GUI test classpath, native generation enabled and headless AWT. This tests the production Height, Flatten and Smooth methods rather than substitutes for the GUI operation classes. From the repository root, run:

```powershell
./tools/build-welt.ps1 -Native -RustToolchain 1.98.1-x86_64-pc-windows-gnu -Goal test -MavenArguments '-Pwelt-brush-tests','-pl','WPGUI','-am','-Dsurefire.failIfNoSpecifiedTests=false'
```

The reactor must include Core so its test fixtures are compiled before GUI tests start. The profile selects `*PipelineParityTest` only in WPGUI and uses the actual production operation classes. The GUI dependency graph now uses public docking and widget artifacts; the Java 17 GUI reactor packaging, four actual brush pipeline tests and seven docking/application checks pass.

## Docking regression tests

Run the desktop docking checks on a machine with a graphical session:

```powershell
./tools/build-welt.ps1 -Goal test -MavenArguments '-Pwelt-docking-tests','-pl','WPGUI','-am','-Dtest=WeltDockingManagerTest,AppDockingIntegrationTest','-Dsurefire.failIfNoSpecifiedTests=false'
```

These checks cover registration, default groups, layout round trips, dynamic palette rename/removal and floating windows. Use the brush profile separately: it deliberately uses headless AWT, while the docking profile exercises real desktop windows.

The docking profile isolates APPDATA under WPGUI/target/docking-test-config and uses separate JVMs for the real application and panel fixtures. It checks a four-tile world opening, panel registration, reset/restoration, floating windows, automatic hiding, palette ID changes, legacy configuration preservation and the remaining free widgets on the Windows system look and feel. It does not read or change the normal application configuration. Optional -Dwelt.docking.appSnapshot=<absolute PNG path> renders the test application's root pane. These functional checks do not establish a speed or memory improvement.

## Interleaved height and theme preparation

`-Dwp.native.gen=true -Dwelt.native.interleavedTheme=true` opts into WHTB v4. The ordinary bulk path remains the default. The v4 transaction applies each quantised height and its exact SimpleTheme immediately, retaining global X/Y order and Java random draws. Prepared local Perlin axes are reused across cells. No extra JNI call or Java per-cell application is introduced. Unsupported themes and older native libraries retain the existing fallback.

This is the foundation for a fused filtered height/theme operation; the complete filtered path is available separately as an experimental WHTB v5 transaction. The shared automatic-biome classifier is used by both biome baking and existing native filters. WHTB v4 releases the legacy height, terrain and selection work arrays, including inactive cached tiles: 96 KiB per cached tile, up to 864 KiB for nine tiles. The immutable smooth neighborhood is still required. This describes internal work storage, not an application-wide memory saving.

`ThemedHeightBrushBenchmark compare 127` now warms both paths twenty times, alternates nine measured pairs and compares all tile planes and the next theme random value. Eight full strokes include strength preparation, snapshots, JNI, grouped edits and event release; fixture creation and GUI redraw are excluded. Standalone `java` and `rust` modes support process-memory measurements. Initial series measured roughly 2x versus scalar Java but did not establish a gain over the preceding native bulk path; timing and process peaks overlap across runs. Java heap allocation is higher in the native path. Keep v4 experimental while the complete filtered pipeline is built and measured.

## Grouped filtered height and theme transactions

WHTB v5 is used by default in the Height, Flatten and Smooth GUI operations for filtered strokes of at least 16,384 cells that apply the theme (`-Dwelt.native.filteredThemedHeight=false` selects Java). Complete strokes measure 1.4 to 1.5 times faster at radius 64 and 1.65 times faster at radius 127. The shared packed planes hold heights, water, terrain, theme layers and filter dependencies. A compiled filter reads these planes after preceding cells have been changed, then quantised height and SimpleTheme run in the original X/Y order. Slope uses a one-cell border; smoothing additionally uses its immutable five-cell neighborhood. Java imports each modified tile through the grouped edit and undo mechanisms. Each supported stroke makes one JNI call across all participating tiles.

The v5 header is 256 bytes. It declares the filter program, shared terrain/biome palette, border, dynamic strength and helper plane indices. Rust validates the complete metadata and theme palette before changing planes or advancing the random stream. Versions 1 through 4 remain supported. Small strokes, unsupported filters/themes/tile classes and unavailable native libraries use the existing Java fallback. The flag is off by default.

`FilteredThemedHeightBrushBenchmark compare` measures eight complete strokes per sample, including filter compilation, strength preparation, buffer copies, JNI, grouped application and event release. The default series warms both paths twenty times and alternates nine measured pairs. It compares all planes and the next theme random value outside timing. Standalone `java` and `rust` modes allow independent process-memory sampling. Fixture creation and screen repaint are outside the timed operation. Configure radius/mode with `welt.benchmark.filteredThemeRadius` and `welt.benchmark.filteredThemeMode`.

## Grouped mountain shaping with theme

Raise Mountain uses the complete native transaction by default for brush radii 64 through 127 when it applies the theme (`-Dwelt.native.themedMountain=false` selects Java). WHTB v6 keeps a 128-byte header and adds modes 6/7 (raise/lower mountain), peak factor at byte 88 and noise scale at byte 92. The kernel uses the existing seed-67 Perlin semantics and Java float expression order. Prepared noise coordinates, packed tile storage and theme workspaces are reused by the worker. Shaping, quantisation and SimpleTheme mutations run together in global X/Y order, with one JNI call and grouped tile application. Unsupported themes, metadata, dimensions and older native libraries retain the previous path. Complete strokes measure 1.2 times faster at radius 64 and 1.7 times faster at radius 127.

`ThemedMountainBrushBenchmark compare 127` alternates nine measured pairs after twenty warmups per path. Eight strokes include brush strength preparation, snapshots, noise/shaping, theme, JNI, grouped edits and event release; fixtures, plane/RNG comparisons and screen repaint are outside timing. `java` and `rust` modes support independent process-memory measurements. `-Dwelt.benchmark.mountainLegacy=true` compares the earlier native-height calculation followed by per-cell Java height/theme application; its arrays are reused and its output is checked against the same Java reference. JFR event `welt.ThemedMountainStroke` bounds the timed operations for profiling. Functional tests compare short/tall height storage, special forces, negative coordinates, holes, random draws, undo/redo and actual GUI dispatch. Runtime gains are specific to this operation; allocations and process peaks do not establish a general memory improvement.

## Experimental native Minecraft import surfaces

`-Dwelt.native.mapSurface=true -Dwelt.packedArrayCube.compactPaletteStorage=true` enables one read-only JNI surface projection per supported Minecraft 1.15/1.18 chunk. Both switches are opt-in. The compact storage switch affects chunk decoding; without it, object-backed sections retain the existing Java scanner. Unsupported chunk implementations, unavailable native libraries and debug logging also keep Java behavior.

WMSF v1 borrows existing section index arrays and transfers palette semantics plus 256 surface records through a direct buffer reused by the worker. Rust prepares the palette once, then computes terrain height, water/lava, snow/frost and above/below-ground structure flags together. Array access may involve JVM copies; it is not guaranteed zero-copy. JNI releases read-only arrays with `JNI_ABORT`. Source materials, block properties, palettes and imported biome processing remain owned by the Java import pipeline.

`org.pepsoft.worldpainter.importing.MapImportBenchmark compare-surface` compares complete disk-backed imports with identical compact storage, Java region/NBT readers, fixed worker counts, alternating order and whole-world hashes. Use `welt.benchmark.importWarmups=20`, `welt.benchmark.importTrials=9`, `welt.benchmark.importSide=8` and `welt.benchmark.importWorkers=1` or `4`. `welt.profile.mapImport=true` reports aggregate worker durations including Java preparation and native execution with JNI transport; these are not wall-clock totals. Caller-thread allocated bytes do not measure all workers, JNI copies or resident memory. Sample peak process working set separately in isolated runs.

The native surface flag remains disabled by default: the current small synthetic fixture does not establish a repeatable complete-import speed or memory improvement. Surface parity is covered across read-only modes and worker counts, with separate 1.15/1.18 tests for fluids, snow, custom materials and unchanged source blocks. Broader real-world/version coverage and an import path avoiding intermediate Java chunk construction are still required before default activation.

### Packed NBT sections for import

`-Dwelt.native.mapSurfacePacked=true` additionally keeps supported read-only 1.18-style block sections in their original padded NBT long arrays and reads them directly in the same native surface call. This flag does not require compact `PackedArrayCube` storage. WMSF v2 source kind 2 describes packed longs; the v1 JNI entry remains available for existing index-array callers. No expanded Java or Rust block-index array is created for these sections. Palettes, metadata buffers and Rust scratch still have explicit bounds.

Only an import visitor requesting packed sections receives this representation. Editing visits and ordinary chunk construction use the original representation. Unsupported widths/lengths or invalid palette indices are handed back to the original decoder, preserving its loading diagnostics. Java block reads, highest-block queries, section-empty checks, named biomes and read-only behavior are retained for a native fallback. `-Dwelt.import.packedSections=true` selects this source representation with the Java scanner when native surface flags are disabled, for parity comparisons.

`MapImportBenchmark compare-packed` compares the original Java import with the complete packed-source Rust import, using identical Java region and NBT readers, fixed workers, alternating trials and whole-world hashes. Measure both allocation and process memory; an allocation reduction does not establish an equivalent reduction of live heap or working set. Both native surface flags remain opt-in while broader maps and versions are assessed.

### Arithmetic around displaced procedural heightmaps

The existing `-Dwp.native.gen=true -Dwelt.native.proceduralGeneration=true` creation path supports a sum, difference, product, minimum or maximum whose one child is a built-in displacement map and whose other child is a serializable procedural tree. Both operand orders are retained. WTGP v2 mode 4 declares the composition in header word 60 and keeps all intermediate height planes in Rust; source evaluation, quantisation, theme application and packed tile writes still use one existing JNI transaction per tile. Existing maximum packets retain WTGP v1 compatibility.

Whole creation parity covers terrain (including custom slots), raw heights, fluids, layers, random state, negative coordinates, both height ranges and live seed changes. Unsupported nested/custom sources and coordinates outside exact float bounds keep Java. Complete 16-tile creation benchmarks, with release Rust, 20 warmups and nine alternating pairs, measured median paired ratios of 1.157 for sum, 0.995 for difference, 1.074 for product and 1.066 for minimum. These are synthetic creation cases, not export measurements or general fork speed claims. Caller allocations were approximately 117 KiB higher per 16-tile creation; separate sum runs sampled process peaks of 134.65 MiB Java / 140.66 MiB Rust. No memory improvement is claimed for this extension.

### Heightmap image export

Heightmap image export retains the original integer and floating-point sample formulas. Float TIFF export skips the bundled TwelveMonkeys TIFF writer, which advertises float support but rejects `TYPE_FLOAT` during writing, and selects the next available compatible ImageIO provider (the JDK TIFF writer on Java 17). Selected and rejected writer resources are disposed. No writer provider ordering is changed globally.

`HeightMapImageExportBenchmark` measures complete image creation, range discovery, pixel transfer, compression and file writing. Decoding and exact sample checks occur outside the timed operation. The fixture includes negative tile coordinates, fractional and negative heights and a missing interior tile. Float validation uses the JDK TIFF reader to retain scientific sample values outside the display range. The benchmark reports caller-thread allocated bytes; process resident memory must be sampled separately. With `-Dwp.native.render=true -Dwelt.native.heightmapImage=true`, plain tiles use one WHIE v1 transaction per tile: a locked raw-height snapshot, in-place Rust conversion, and row-wise raster application. One 65,568-byte direct frame and two 128-element row arrays are reused per worker. All four formats preserve their formulas, holes remain zero, and custom tile implementations, incompatible rasters or missing native symbols retain Java. This path is optional; compression and file writing still use ImageIO. `compare` alternates Java/Rust order after warmup and requires native coverage and decoded sample parity for every generated image. `java` and `rust` run separate processes for memory sampling. `-Dwelt.native.heightmapImageProfile=true` reports cumulative preparation, JNI/conversion and raster-application times.

On the synthetic 1024 by 1024 fixture (63 present tiles), 20 warmup pairs and 9 measured pairs with release Rust gave a median paired ratio of 1.47 for low-resolution PNG (50.946/35.252 ms medians) and 1.09 for normalised TIFF (306.751/281.573 ms). Caller-thread allocation medians were equal within each paired run. Separate PNG process peak RSS samples were 143.92 MiB for Java and 147.90 MiB for Rust; no memory improvement is established. These are complete heightmap image saves, not Minecraft world-export timings.

## Compact schematic object loading

`-Dwp.native.gen=true -Dwelt.native.schem=true` enables optional compact loading of Sponge schematic objects. One JNI transaction per object validates and decodes the original varints, derives the inferred offset and waterlogged setting, and writes one-byte or two-byte palette indices. Random block access stays in Java; palette materials, custom properties, entities and metadata retain their existing representations. The JNI array access may copy on some JVMs and is not advertised as zero-copy.

The native path supports palettes up to 65,536 entries and volumes up to 4,194,304 cells. Unsupported inputs, malformed varints and absent native symbols retain the original Java path. Schematic versions 1, 2 and 3 are covered. Clones share the immutable index representation. Historical project streams are readable; new streams keep the historical `int[]` representation for older WorldPainter readers. Saving a compact object consequently allocates an expanded temporary array. Native project reload repacks that array when enabled.

Complete loading measurements with release Rust, JDK 17, 20 warm-up pairs and nine alternating measured pairs, for eight synthetic 64-cubed objects, gave Java/native medians of 5.760/5.239 ms (median paired ratio 1.068) for periodic data and 30.993/23.860 ms (ratio 1.305) for coordinate-hashed data. These ratios describe loading, not Minecraft export or the whole editor. Caller allocations fell from 10,545,024 to 4,253,696 bytes and retained block indices from 8 to 2 MiB. Separate processes holding the loaded library measured post-GC total heap usage of 25,656,888/11,251,224 bytes, including all JVM roots, and peak RSS of 145.61/150.88 MiB. The process peak did not improve. The compatible save benchmark measured 44.470/48.783 ms and 209,800/8,598,536 caller-allocated bytes. The feature remains opt-in because storage savings do not imply lower peak memory or faster saving. `welt.native.schemProfile=true` reports cumulative preparation and JNI time, including warm-up.
## Vanilla structure loading through Rust

Vanilla `.nbt` structures are loaded through Rust by default (`-Dwelt.native.structure=false` selects Java). Java decompresses a bounded prefix and invokes Rust once per object. Rust validates the raw NBT, extracts and deduplicates positions with the original last-listed-state semantics, and returns compact indices plus a filtered NBT root. Java still constructs materials, entities, block entities and metadata. Block entities retain input order, including duplicate positions. Unknown metadata and custom material properties are preserved. Random access remains in Java, with no JNI per block.

Structure ABI v1 is a 64-byte little-endian header followed by compact storage and the original big-endian NBT fields needed by Java. Header words are magic `WSTR`, version, storage mode, storage byte count, unique block count, width, length, height, palette count, NBT offset, NBT size, frame size, sparse slot count and dense index stride. Dense indices use one or two bytes and reserve zero for absent positions. Sparse storage uses sorted signed coordinate/state records and a native-built open-addressed table of record indices. The representation is selected by retained byte count, not just volume. Negative/out-of-volume positions remain accessible in sparse mode. Offset inference scans sparse records once rather than traversing the empty volume.

Limits are 16 MiB of decompressed source, 262,144 listed blocks, 65,535 palette entries and 262,144 cells for dense storage. Unsupported or malformed input and absent symbols use the original reader. Oversized inputs resume through the original reader after the bounded prefix. The prefix is retained when decompression reports an error so a complete first root can retain Java's tolerance for a damaged later GZIP member. JNI array borrowing may copy on a JVM; this is not a zero-copy claim. Temporary arrays are released after loading; there is no permanent large worker cache.

Historical project streams retain the six original Structure fields, including `Map<Point3i, Material> blocks`. Compact instances expand that map during saving. Both directions are checked against a compiled historical source fixture. Project reload retains the historical map by default. The optional `welt.native.structureProjects=true` route repacks supported historical maps after deserialization, as described below. Saving preserves compatibility but allocates more memory.

With release Rust, JDK 17, 20 warm-up pairs and nine alternating measured pairs on four synthetic 24-cubed objects, complete in-memory GZIP/NBT loading measured Java/native medians of 130.315/10.905 ms for dense data (median paired ratio 11.950), 8.483/0.889 ms at about 1/16 occupancy (ratio 9.496), and 2.227/0.420 ms at about 1/64 occupancy (ratio 5.705). Dense caller allocation fell from 49,124,544 to 6,365,920 bytes. Separate dense processes holding the library measured post-GC total heap of 12,465,104/9,311,960 bytes and sampled peak RSS of 303.90/180.04 MiB. These are synthetic loading measurements, not Minecraft export gains or whole-editor gains; disk time is excluded and RSS includes startup, warm-up and validation.

Complete block-access measurements gave paired ratios 1.765 for dense data, 1.307 at about 1/16 occupancy, but 0.536 for the genuinely sparse hashed representation (0.530/0.992 ms). Compatible saving measured 59.777/60.504 ms (paired ratio 0.992), with caller allocations of 2,314,216/6,460,072 bytes. The feature remains opt-in because improved loading and retained storage do not make every access pattern or project save faster. `StructureLoadBenchmark` supports `java`, `rust` and `compare`, load/access/save operations, and `welt.benchmark.structureSparseMask` to exercise both layouts.
## BO2 text loading through Rust

BO2 objects are loaded through the `welt-objects` crate by default (`-Dwelt.native.bo2=false` selects the Java reader). Dense objects load about 1.8 times faster with a third of the allocations. Java reads a bounded ASCII source and performs one JNI transaction per object. Rust parses metadata spans, block specifications, branches and bounds into a versioned WBO2 v1 frame. Java resolves materials and constructs the existing `HashMap<Point3i, Bo2BlockSpec>` in source order. Duplicate coordinates retain the last specification, while bounds include every source record. Line endings, metadata trimming, signed coordinates and branch values follow the original reader. Block access, connectivity inference, cloning and historical project serialization keep their Java implementations; there is no JNI per block.

The native path accepts sources up to 16 MiB, 262,144 block records and 65,536 metadata records. Unsupported or malformed sources use the original reader and its exceptions. Missing native libraries or symbols also keep Java loading available. The original stream is closed once, including native fallback. The JNI array lease may copy on some JVMs; this is not a zero-copy interface. BO3 parsing and external tile-entity files are not handled by this path.

Complete in-memory loading with release Rust and JDK 17, 20 warm-up pairs and nine alternating measured pairs, for four dense synthetic 24-cubed objects, measured Java/native medians of 16.865/7.315 ms, with median paired ratio 2.289 (range 1.112 to 2.811). Caller allocations were 28,078,464/9,524,192 bytes. A larger sparse fixture, sixteen 32-cubed objects at approximately 1/16 occupancy, with 40 warm-up pairs, measured 5.759/3.546 ms and paired ratio 1.628 (range 1.341 to 3.332), with 17,223,424/5,973,888 caller-allocated bytes. Fixture validation runs outside timing and asserts successful native coverage for every object.

Separate dense-loading processes holding the last library measured post-GC total heap usage of 14,771,464/15,094,840 bytes and peak RSS of 260.95/152.07 MiB, sampled every 150 ms. Retained storage did not improve: both paths keep the original Java object maps. Process peaks include startup, warm-up and validation and may vary with GC. A complete dense block-access sweep measured 2.173/0.650 ms, but executes the same Java access code and should not be treated as a Rust accessor speedup; object allocation layout and GC can influence that result. These synthetic measurements do not establish a Minecraft export or whole-editor gain. The feature remains opt-in. `Bo2LoadBenchmark` supports `java`, `rust`, and `compare`, plus `welt.benchmark.bo2Side`, `welt.benchmark.bo2Objects`, `welt.benchmark.bo2Sparse`, `welt.benchmark.bo2Warmups` and `welt.benchmark.bo2Operation=access`.
## BO3 random blocks and complete-load baseline

BO3 random specifications use the same historical Java `Random` sequence and ordered chance checks. A coordinate-only protected base constructor lets the subclass resolve its material dynamically while the public ordinary-block constructor still rejects missing materials. Random alternatives are serializable so BO3 project saves retain materials, chances and tile entities. `Bo3RandomBlockRegressionTest` covers draw order, the final-alternative fallback, a guaranteed alternative without a random draw, NBT coordinate conversion, wrapped external NBT, cloning and project save/reload. The serialized fields of ordinary BO2 specifications are unchanged.

`Bo3LoadBenchmark` measures complete file loading, including external NBT opens/decompression when present, rather than an isolated text parser. Parameters are `welt.benchmark.bo3Side`, `welt.benchmark.bo3Objects`, `welt.benchmark.bo3Warmups` and `welt.benchmark.bo3Scenario` (`flat`, `mixed`, or `nbt`). Fixture creation and full block/material/tile-entity validation run outside timing. Only the fixture files created by that benchmark are deleted afterwards.

The Java reference with JDK 17, four synthetic 16-cubed objects, 20 warm-up rounds and nine measurements gave flat/mixed/NBT medians of 11.596/12.260/31.199 ms, caller allocations of 11,050,560/12,295,712/12,707,328 bytes, post-GC whole-process heap of 10,837,864/10,974,760/11,141,560 bytes, and peak RSS of 159.54/170.72/191.55 MiB sampled every 150 ms. The NBT fixture has one external tile-entity reference per 128 blocks. These are baseline measurements, not Java/Rust gains; BO3 loading still uses Java. Disk cache, startup, validation and GC affect the process-memory samples.
## Optional grouped BO3 loading

BO3 objects are parsed by one Rust transaction per object by default (`-Dwelt.native.bo3=false` selects the Java reader); complete loading measures 1.4 to 1.7 times faster with a third of the allocations. WBO3 v1 contains ordered metadata/warning/block events, alternatives and a table of distinct material spans. Java resolves materials lazily in source order and retains its original block maps, chance checks and shared `Random` implementation. Coordinate axes, duplicate replacement, bounds, metadata, warning prefix precedence and file-relative NBT names follow the existing reader. Malformed or unsupported syntax requests that reader; missing native libraries/symbols keep it available too.

Repeated external NBT references use transaction-local pristine templates, with a deep clone for every placed tile entity. This treats a repeated file as one snapshot during one object load. No template survives that load or is shared between workers. The cache holds at most 64 templates and excludes files larger than 1 MiB compressed. This limits template count, not decompressed NBT size; parsing keeps the existing Java NBT reader. Custom tags and independent payloads are covered by parity tests. The native text transaction is bounded to 16 MiB, 262,144 block records, 524,288 alternatives, 300,000 events and 65,536 distinct material specifications. No JNI is used during block access or random selection. The original Java project representation remains unchanged.

With release Rust and JDK 17, eight synthetic 24-cubed objects, 30 warm-up pairs and nine alternating measured pairs, complete loading gave Java/native medians and median paired ratios as follows:

| Scenario | Java ms | Native ms | Paired ratio | Ratio range | Caller allocation Java/native bytes |
| --- | ---: | ---: | ---: | ---: | ---: |
| Ordinary blocks | 48.864 | 45.123 | 1.031 | 0.911–1.454 | 74,567,744 / 21,466,624 |
| Random alternatives in 1/8 of blocks | 73.745 | 54.841 | 1.241 | 0.840–1.505 | 83,003,072 / 26,001,408 |
| Mixed plus an external NBT reference per 128 blocks | 157.387 | 62.376 | 2.523 | 1.995–2.962 | 85,717,824 / 26,268,032 |

The ordinary case does not demonstrate a substantial speed gain; map construction and Java access remain costly. The NBT gain includes template reuse in Java, not just Rust parsing. Caller allocation drops about 69–71%, while retained block storage remains the same. Separate processes with the smaller four-object 16-cubed library measured post-GC whole-process heap of 10,905,512/11,149,704 bytes (ordinary) and 11,158,704/11,447,896 bytes (NBT), with peak RSS of 157.76/143.79 MiB and 185.31/167.22 MiB respectively, sampled every 150 ms. Retained heap did not improve. Startup, warm-up, validation and GC affect RSS. These are synthetic complete-load measurements, not whole-editor or Minecraft-export speedups. The path remains opt-in. `Bo3LoadBenchmark java|rust|compare` validates native coverage outside timing; its existing scenario/dimension/warm-up options also apply to paired runs.
## Legacy schematic analysis and extended-material access

A grouped native path (on by default; `-Dwelt.native.legacySchematic=false` selects Java) handles Alpha `.schematic` objects containing extended numerical IDs in `AddBlocks`. The existing `Blocks`, `Data` and nibble-packed `AddBlocks` arrays remain authoritative; no duplicate voxel-index storage is introduced. One JNI transaction per object borrows those arrays and a reusable worker-owned WLSC v1 direct buffer. Rust computes the first occupied plane, inferred offset and horizontal connection setting together. Java retains NBT parsing, entities, metadata, explicit WorldEdit offsets/origins and material instances. Array leases may copy on some JVMs.

The worker prepares the 4,096 built-in state rules once, then reads only nonzero `AddBlocks` nibbles to resolve distinct extended states for each object. Name groups preserve Java name-reference equality. The 512 KiB semantics buffer, bit set and name groups belong to the worker. Each object retains only a small sorted extended-state/material table and scalar results. Block access uses this Java table without JNI; new states introduced by live array edits use the original material lookup. The cache is transient and reconstructed on enabled project reloads, keeping the historical serialized fields unchanged. The original low-byte mask, including IDs whose low byte is zero, is preserved.

Malformed arrays, nonpositive dimensions, volumes above 16,777,216, unavailable libraries/symbols and objects without extended IDs keep Java inference. The ordinary-ID path was measured and did not justify native preparation; its dispatcher performs no JNI analysis. This is a selective path, not a default acceleration claim for every legacy object.

Release Rust, JDK 17, eight synthetic 64-by-48-by-32 objects, 20 warm-up pairs and nine alternating measured pairs produced the following complete-operation results:

| Operation / data | Java ms | Native ms | Median paired ratio | Ratio range | Caller allocation Java/native bytes |
| --- | ---: | ---: | ---: | ---: | ---: |
| GZIP load, periodic extended IDs | 45.780 | 6.980 | 6.806 | 6.146–13.325 | 63,725,440 / 2,069,760 |
| Raw NBT load, periodic extended IDs | 27.411 | 2.997 | 7.577 | 4.957–12.004 | 63,713,792 / 2,058,112 |
| GZIP load, coordinate-hashed extended IDs | 50.319 | 15.923 | 3.160 | 2.054–5.378 | 59,352,704 / 2,069,568 |
| Complete block-access sweep | 46.793 | 9.115 | 5.012 | 3.294–9.199 | 65,434,944 / 7,550,016 |
| Compatible compressed project save | 13.644 | 13.662 | 1.015 | 0.562–1.724 | 46,744 / 46,744 |

The gain combines Rust inference and Java extended-material lookup reuse; it is not attributable to the Rust kernel alone. Saves and project reloads are validated outside the save timer. Ordinary-ID loading measured 2.481/2.679 ms with paired ratio 0.934 and no native analyses; ordinary access measured 3.175/3.169 ms with ratio 1.002. No ordinary-ID speedup is established. Each enabled extended load/access series verifies 232 successful native analyses including warm-up; save/reload verification produces 464.

Separate extended-loading processes measured post-GC whole-process heap of 10,835,648/11,167,600 bytes and peak RSS of 178.24/172.41 MiB, sampled every 150 ms. Retained heap did not decrease, and process-peak savings are small despite approximately 97% fewer caller allocations on the periodic load case. RSS includes startup, warm-up and validation. These figures describe object-library loading/access, not Minecraft export or the whole editor. `LegacySchematicBenchmark java|rust|compare` also supports raw/noisy/ordinary-ID fixtures and load/access/save operations through its `welt.benchmark.legacy*` options.

## Compact editor object snapshots

Compact `GenericObject` snapshots are used by default (`-Dwelt.native.objectSnapshots=false` selects the previous storage). A distinct-material identity palette reserves index zero for absent blocks; present `Material.AIR` remains distinct. Rust packs byte or little-endian short indices with one JNI transaction per newly captured object. Immutable generic snapshots share their private storage when copied; there is no JNI during block access or immutable copies. Entity collections and attributes retain their existing copy semantics.

Sponge `.schem` snapshots borrow the existing integer or packed index plane and remap its palette directly in Rust. They avoid a temporary material-reference plane and per-block Java material lookup. This source capability is explicit through `CompactObjectSource`; unsupported sources keep the original X/Y/Z traversal, including random material selection order, before optional compaction. Material identity, custom properties, masks and coordinate indexing remain Java-compatible. Empty volumes, palettes above 65,536, volumes above 16,777,216, invalid indices and missing native libraries/symbols retain the Java representation. Source capture may allocate temporary arrays and JNI array borrowing may copy on some JVMs.

The historical `Material[] data` serialization field and UID remain intact. Compact objects expand only for serialization, and enabled readers compact the restored array. Bidirectional project checks run separate JVMs against the historical `GenericObject` class, including a class-version assertion. Existing readers do not require the compact class. This compatibility choice increases save-time allocation and can slow saving; the path is opt-in.

Release Rust, JDK 17, fixed single caller, 20 warm-up pairs and nine alternating measured pairs gave the following complete snapshot operations on synthetic libraries:

| Operation | Java ms | Compact ms | Median paired ratio | Caller allocation Java/compact bytes |
|---|---:|---:|---:|---:|
| Copy eight 64-cubed Sponge selections | 65.049 | 27.650 | 2.493 (1.835–2.963) | 8,391,744 / 2,104,320 |
| Copy eight existing immutable 96×64×48 generic objects | 50.277 | 0.010 | 5996 (4129–16389) | 9,440,320 / 3,008 |
| Read every block of the generic library | 48.923 | 45.120 | 0.844 (0.631–1.449) | 14,155,968 / 14,155,968 |
| Save the generic library, five warm-up pairs | 240.214 | 301.429 | 0.815 (0.645–1.432) | 273,480 / 9,710,792 |

The very large immutable-copy ratio comes from sharing already captured storage, not Rust arithmetic. Initial conversion is outside that copy timer; the Sponge row includes complete snapshot conversion. Access does not demonstrate a gain, and save throughput regresses. Ratios are medians of paired runs, so they need not equal the ratio of the two independent medians. These results are not whole-editor or Minecraft-export speedups.

Separate Java/compact processes retaining the generic source and eight copies measured post-GC whole-process heap of 27,719,248 / 9,472,768 bytes and peak RSS of 329.60 / 91.12 MiB, sampled every 150 ms. Peak RSS includes startup, warm-up, validation and temporary arrays. Heap reduction in this fixture is about 66%; shared identical snapshots particularly favor the compact representation. Distinct snapshots and different palettes require separate measurements. `GenericObjectBenchmark compare` alternates modes and validates all blocks outside timing; `welt.benchmark.genericSource=schem`, `genericOperation=copy|access|save`, `genericObjects` and `genericWarmups` select the scenario. Standalone mode measures retained heap. `javaReferenceSlotBytes` is the equivalent Java reference-plane size, not compact storage.
## Composed editor object transformations

Rotation/mirror snapshot chains are composed natively by default (`-Dwelt.native.objectTransforms=false` disables it) for chains rooted in a compact immutable `GenericObject`. Java collects at most 64 exact, unmodified `RotatedObject`/`MirroredObject` wrappers. Rust composes their inverse horizontal coordinate maps and scans the existing palette-index plane once in one JNI call per output object. Java applies the original `Material.rotate`/`mirror` rules once per distinct palette entry and transformation, with the platform belonging to each wrapper. No material-reference plane, per-block JNI or intermediate transformed voxel plane is created. The copied snapshot continues using compact storage.

Offsets, entity orientation/positions, tile entities, attributes and saved projects use the existing Java wrapper behavior. Non-generic sources, non-compact sources, overridden wrappers, altered dimensions, longer chains and unavailable native symbols retain Java traversal. This includes dynamically chosen materials. Sponge `.schem` roots also support direct fused transformations as described below. Other import-format roots currently require capturing an immutable generic object first to use the composed path. The feature remains opt-in and is not a claim that all object transformations or the entire editor now execute in Rust.

JFR of the complete Java rotation–mirror–rotation snapshot scenario showed string case conversion, hash lookup and material orientation lookup among sampled methods. Its standalone median was 115.087 ms for eight 96×64×48 objects with 221,776,768 caller-allocated bytes. Samples include warm-up, startup and validation, so they do not establish precise stage percentages. The native boundary borrows one compact input plane, prepares a small operation/palette table and returns one owned byte plane; only dimensions and ordinary metadata are applied afterwards.

With release Rust, JDK 17, one caller, 20 warm-up pairs and nine alternating measured pairs, complete snapshot construction of the same eight-object library measured:

| Transformation | Java ms | Compact ms | Median paired ratio | Ratio range | Caller allocation Java/compact bytes |
|---|---:|---:|---:|---:|---:|
| Clockwise quarter turn | 89.930 | 10.673 | 8.554 | 7.310–13.014 | 94,374,784 / 2,366,272 |
| X mirror | 99.675 | 10.431 | 9.716 | 5.533–10.466 | 80,219,200 / 2,366,464 |
| Three-quarter turn, Y mirror, quarter turn | 214.031 | 11.015 | 19.443 | 15.725–52.149 | 221,776,768 / 2,369,280 |

These gains include eliminating repeated Java material transformations; they are not Rust-kernel-only gains. The source object is already captured before timing; output snapshots and transformation work are timed together. All output blocks are compared with the Java wrapper outside timing. The measurements concern synthetic snapshot operations, not whole-editor interaction or Minecraft export.

Separate processes for the combined scenario measured post-GC whole-process heap of 27,718,296 / 11,880,960 bytes and peak RSS of 199.47 / 205.05 MiB, sampled every 150 ms. Peak RSS includes startup, warm-up, validation and allocations. An earlier series measured 209.01 / 174.56 MiB; no reliable RSS reduction is established. Heap after GC is about 57% lower in the final fixture. `welt.benchmark.genericTransform=rotate1|mirrorX|combined` selects a scenario in `GenericObjectBenchmark compare`; standalone mode supports memory measurements. Parity covers non-cubic dimensions, null versus air, directional/custom materials, old and modern platforms, mixed-platform chains, wide palettes, offset/entity/tile-entity transforms, save/reload, subclass/dimension fallbacks, bounded chains and concurrent transactions. Set `welt.test.requireObjectTransforms=true` to make native availability mandatory in the transform tests.
## Direct transformed Sponge snapshots

The object-snapshot and object-transform flags now cover rotation/mirror chains rooted directly in Sponge `.schem` objects, without first copying the source to `GenericObject`. `CompactTransformedObjectSource` supplies the complete indexed-source transaction. Both historical integer planes and native byte/short planes are supported; `welt.native.schem` need not be enabled for the former. Java keeps material/platform semantics and prepares the distinct-material palette and source-index remap. Rust validates source indices, composes the coordinate chain and writes remapped indices directly into the final snapshot plane. One JNI call handles the whole chain; there is no intermediate voxel plane in Java or Rust. Shared coordinate traversal also serves generic object transforms.

The source object, palette and arrays remain unchanged. Null and ordinary air palette entries follow the original Sponge mask rule; other air variants and custom properties retain their existing semantics. Empty/oversized objects, invalid arrays or indices, unavailable symbols and unsupported wrappers retain the Java traversal. JNI array leases may copy internally. Entity, attribute and project persistence behavior stays in the existing Java classes.

JFR of the full Java three-step snapshot operation identified string case conversion, hashing, `Material.withProperty` and wrapper mask calls among sampled methods; its standalone median was 196.970 ms with 197,135,232 caller-allocated bytes for eight 64-cubed objects. Samples include startup, warm-up and validation and do not establish precise stage percentages. The fused boundary reads an existing indexed plane, prepares only palette/operation tables, runs validation and coordinate/remap work in Rust and attaches the final compact plane to the Java snapshot.

Release Rust, JDK 17, one caller, 20 warm-up pairs and nine alternating measured pairs gave these complete transformed snapshot measurements with integer-backed Sponge sources:

| Transformation | Java ms | Fused ms | Median paired ratio | Ratio range | Caller allocation Java/fused bytes |
|---|---:|---:|---:|---:|---:|
| Clockwise quarter turn | 85.319 | 13.499 | 6.348 | 4.630–7.871 | 71,306,112 / 2,107,712 |
| X mirror | 55.769 | 8.432 | 6.746 | 3.886–7.960 | 71,306,304 / 2,108,096 |
| Three-quarter turn, Y mirror, quarter turn | 208.362 | 13.649 | 14.831 | 14.324–25.589 | 197,135,232 / 2,110,912 |

Input-file loading is outside the snapshot timer; output construction and all three transformations are included. Each output block and mask is compared with the Java wrapper outside timing. These are synthetic transformed-snapshot measurements, not file-loading, whole-editor or export speedups. Separate processes for the combined case measured post-GC whole-process heap of 27,742,232 / 13,364,400 bytes (about 52% lower) and peak RSS of 169.89 / 170.37 MiB, sampled every 150 ms. Peak RSS includes startup, validation, warm-up and temporary allocations; no process peak-memory reduction is established.

`GenericObjectBenchmark compare` accepts `welt.benchmark.genericSource=schem` together with `genericTransform=rotate1|mirrorX|combined`. Parity tests exercise Sponge versions 1–3, integer and packed source representations, mixed-platform chains, wide source/target palette indices and invalid-index output preservation. The Rust fused kernel is compared with separate remapping/transformation over all 216 three-operation combinations. Source objects and saved-project fields remain compatible with the existing readers.
### Compact symmetric brush caches

The twelve built-in symmetric brushes now cache their full-strength quadrant in a flat float plane. Changing intensity reuses that shape instead of recalculating distance, cosine or square root at every pixel. Radius changes reuse private buffers; cloning shares the full-strength plane and detaches it before a subsequent radius edit. Mutable intensity planes remain private. Level-dependent custom subclasses retain the original recalculation behavior. Shape formulas, float multiplication order and brush painting values are unchanged.

Optional `-Dwp.native.gen=true -Dwelt.native.brushCache=true` enables one bulk JNI intensity update for planes of 4,096 to 4,194,304 floats. A short arithmetic-only critical section borrows both arrays; the JVM may still choose to copy them. Invalid inputs and a missing symbol request the Java loop. No JNI call occurs per pixel. **This flag is off by default:** warmed alternating Java-versus-Rust trials on the compact cache did not establish a reliable native speed gain (paired medians 0.883 at radius 255 and 0.992 at radius 511). The measured improvement comes principally from retaining shape data and sharing caches, and does not depend on enabling Rust.

`org.pepsoft.worldpainter.brushes.BrushCacheBenchmark` in WPGUI test sources compares the complete intensity/radius/copy interactions, including sampled strength reads. For the original baseline, compile `SymmetricBrush.java` and `RadialBrush.java` from revision `43f04c6` into a separate directory and supply `-Dwelt.benchmark.originalBrushes=<that directory>`. Its child-first loader isolates both classes and their generated nested classes while sharing the Brush API. Controls are `welt.benchmark.brushOperation=level|radius|clone`, `brushRadius` (default 255), `brushWarmups` (default 12), and `brushMode=compare|scaling|original|current`. `scaling` alternates the compact Java and Rust implementations; `original`/`current` run separately for retained-memory measurements. Warm-up pairs precede nine trials with alternating order. Allocation counters cover the calling Java thread; checksums consume results. Parity tests also compare every pixel with an independent scalar oracle, and optionally with the original classes. `welt.test.requireBrushCache=true` makes actual JNI execution mandatory and exercises concurrent transactions.

Final release-DLL / JDK 17 measurements, fixed single caller, radius 255:

| Complete interaction | Original median | Default compact Java median | Paired ratio | Caller allocation per trial |
| --- | ---: | ---: | ---: | ---: |
| Eight intensity changes across all 12 brushes plus sampled reads | 71.5418 ms | 1.9276 ms | 38.213x (34.996–63.101) | 0 / 0 bytes |
| Eight alternating radius changes across all 12 brushes plus sampled reads | 60.3186 ms | 48.3100 ms | 1.231x (1.204–1.338) | 0 / 0 bytes after warm-up |
| 96 copies of the 12 brushes at intensity 0.875 plus sampled reads | 17.7090 ms | 7.6561 ms | 2.842x (0.188–9.302) | 51,326,608 / 25,176,208 bytes |

Copy timing is sensitive to GC: individual pairs include slowdowns, so a stable copy speed factor is not established. The allocation reduction is about 51%. Separate original/current processes retaining 96 copies and their source brushes measured post-GC whole-process heap of 59,724,208 / 33,304,376 bytes (about 44% lower) and sampled peak RSS of 545.38 / 311.33 MiB. RSS includes warm-up, GC and temporary clones and is one process pair, not a universal memory guarantee. These figures describe brush preparation and copying, **not whole-editor interactions or export speed**. Java2D bitmap scaling and rotated-brush interpolation are still handled by their existing Java implementations.
### Bulk source masks for rotated symmetric brushes

`-Dwp.native.gen=true -Dwelt.native.brushRaster=true` optionally expands a cached symmetric brush quadrant directly into the byte raster consumed by `RotatedBrush`. Rust mirrors and quantizes each quadrant value once and writes its symmetric positions in the existing destination array, in one JNI call per brush preparation. No additional persistent mask cache or intermediate plane is retained. The cache stride may exceed the current radius after buffer reuse. Java's `(byte) (strength * 255)` conversion is reproduced, including NaN, infinities, saturation to int and low-byte truncation. Java2D still performs the existing bicubic affine interpolation with unchanged bounds, rounding, dimensions and level application. Other brush implementations, unsupported sizes and unavailable symbols use the original Java source-mask loop.

The flag remains off by default. `RotatedBrushBenchmark` measures four complete rotated-brush constructions at angles 17, 73, 133 and 271 plus sampled strength reads, using a cosine square brush at intensity 0.75. Shape setup precedes timing; clone construction, source mask creation, Java2D interpolation and result reads are included. With the release DLL, JDK 17, 20 warm-up pairs, nine alternating Java/Rust trials and one caller:

| Radius | Java median | Rust median | Median paired ratio (range) | Calling-thread allocation |
| --- | ---: | ---: | ---: | ---: |
| 255 | 10.7185 ms | 10.5842 ms | 1.053x (0.941–1.289) | 3,706,416 / 3,706,416 bytes |
| 511 | 44.9935 ms | 40.8267 ms | 1.093x (1.038–1.162) | 14,820,128 / 14,820,128 bytes |

The small-radius result includes slower pairs. This is a modest brush-preparation improvement, not a gain for the whole editor or export. Interpolation stays in Java2D; further rotation optimization is deferred.

Separate radius-255 processes retaining the four resulting brushes measured post-GC heap of 4,759,520 / 6,419,512 bytes and peak RSS of 130.06 / 107.16 MiB when only Rust loaded the native library. A controlled pair preloading the same library in both processes measured heap of 6,450,576 / 6,418,120 bytes and RSS of 107.76 / 107.90 MiB. The source/output planes have identical sizes; **no retained-memory or RSS reduction is established**. Standalone calling-thread allocation differed by only 96 bytes per four preparations (3,706,416 / 3,706,512). RSS is sampled every 150 ms and includes startup and warm-up.

Benchmark controls: `welt.benchmark.rotatedRadius`, `rotatedWarmups`, `rotatedMode=compare|java|rust`, and `welt.benchmark.preloadSlices=true` for equal library initialization in memory runs. `welt.test.requireBrushRaster=true` asserts real symbol execution in benchmark/native parity runs. `RotatedBrushParityTest` compares every final pixel, bounds and strengths against the original Java preparation across all six square built-ins, radius zero, positive and negative angles, quarter turns, levels, radius edits, clone independence, asymmetric custom quadrants, retained source strides and special float conversions. Native-only tests are explicitly skipped without the mandatory property; direct release runs with `-Xcheck:jni` pass all ten cache/raster tests. The five scoped Rust brush-cache tests pass in release. Full GUI Maven compilation and the targeted Java fallback/docking/painting suite succeeded; the final Maven run discovered 20 tests with four native-only skips, with no failures.
### Live image-range analysis for heightmaps and masks

With `-Dwp.native.gen=true`, supported integer image-range discovery now uses Rust by default. Set `-Dwelt.native.imageRanges=false` to force the original Java scan. `BitmapHeightMap.getRange()` and the real `MaskImporter` constructor share `ImageRangeAccess`, which reads existing primitive image banks without building another image-sized sample plane. A caller-owned layout and two extrema are reused for all stripes; each JNI call scans at most 65,536 pixels. The JVM may choose to copy critical arrays, but the implementation itself allocates no full-frame conversion buffer. All array type/length/layout checks happen before borrowing, including primitive type checks in the native entry point itself. Critical sections contain only bounded arithmetic and array access.

Standard component, interleaved and banded raster layouts support byte, unsigned-short, signed-short and integer banks, including bank offsets, row padding, channels, cropped images and translated children. Packed/indexed layouts, custom image/raster/sample-model/data-buffer subclasses, invalid layouts and unavailable libraries/symbols retain Java behavior. Dimensions above 65,536 in either direction also fall back. Image callers preserve their zero-origin coordinate and dimension rules. The API does not expose mutable cache storage.

Integer stripes reduce extrema in their original integer type, then compare against the original caller seeds. Row order is used only when stopping at full type bounds makes the result independent of traversal. Signed-short values read as unsigned 32-bit samples keep their historical Java conversion. Mask integer scans require exact equality of extrema with their stop bounds; bitmap and floating mask scans use inequalities. Floating comparisons retain the exact column-first visitation order, NaN handling, signed-zero ties and early termination. Float/double range discovery remains Java unless explicitly enabled with `-Dwelt.native.floatingImageRanges=true` as well: initial alternating measurements around 1.0x did not establish a native speed gain.

The JNI layout v1 consists of 11 integers: primitive kind, unsigned flag, bank offset, pixel stride, row stride, start X, start Y, stripe width, stripe height, row-major flag and exact-stop flag. Primitive kinds are 0 byte, 1 unsigned short, 2 signed short, 3 integer, 4 float and 5 double. Result storage holds the evolving minimum and maximum. A completed stripe returns 0, a satisfied stop condition returns 1, and unsupported/invalid input returns -1 before output mutation. Each analysis owns its metadata and output; shared image banks are read-only during the call.

`ImageRangeBenchmark` in WPGUI tests measures fresh bitmap construction plus complete range discovery, or the complete mask-importer constructor, over an already decoded image. File decoding, tile creation, mapping and the full world import are outside the timer. Defaults are a 1024-square fixture, 12 warm-up pairs and nine alternating Java/Rust trials, with one caller. Controls: `welt.benchmark.rangeKind=byte|ushort|float|double`, `rangeCaller=bitmap|mask`, `rangeSize`, `rangeWarmups`, `rangeMode=compare|java|rust`. `welt.test.requireImageRanges=true` asserts that the actual raster adapter executes the release DLL before measurement; floating experiments additionally require the floating flag.

Final JDK 17 / release-DLL results after exact-stop and type validation:

| Image / caller | Java median | Rust median | Median paired ratio (range) | Calling-thread allocation |
| --- | ---: | ---: | ---: | ---: |
| 1024² unsigned short / bitmap | 1.5696 ms | 0.0938 ms | 19.517x (7.978–22.344) | 184 / 320 bytes |
| 1024² unsigned short / mask | 1.8583 ms | 0.0923 ms | 20.055x (6.820–25.811) | 136 / 304 bytes |
| 1024² byte / bitmap | 2.2792 ms | 0.0472 ms | 48.288x (23.094–65.305) | 184 / 320 bytes |
| 1024² byte / mask | 2.0336 ms | 0.1119 ms | 17.744x (5.245–56.859) | 136 / 304 bytes |
| 4096² unsigned short / bitmap | 616.5186 ms | 4.5695 ms | 130.910x (85.489–178.517) | 184 / 320 bytes |

The original column-first scan has poor locality on large integer images. Timings vary substantially: an earlier complete-analysis series on 4096² measured 335.6869 / 3.9406 ms, median paired ratio 86.118x. These are image-analysis gains, **not world import, world creation, whole-editor or export speed factors**.

Separate 4096² bitmap processes with five warm-ups, nine trials and the same release library preloaded measured post-GC whole-process heap of 37,628,272 / 37,627,632 bytes and sampled peak RSS of 103.13 / 103.65 MiB. The decoded unsigned-short image retains 32 MiB of sample data in either mode. No retained-memory or peak RSS reduction is claimed. Extra Java allocation is bounded metadata (136 bytes per bitmap analysis, 168 per mask analysis), with no allocation per stripe. RSS sampling is every 150 ms and includes startup, image generation and warm-up.

`ImageRangeParityTest` direct runs with `welt.test.requireImageRanges=true`, the floating experimental flag set by the tests, and `-Xcheck:jni` pass ten tests covering real callers, all primitive formats, signed-zero/NaN/infinity cases, exact stops, historical seeds, subimages, channels, bank offsets, padding, translated children, clone-free concurrent reads, custom-image dimensions and Java fallback, invalid frames and incorrect JNI source types. Five Rust image-range tests pass in release. Full GUI Maven compilation and bitmap import/generation/preview plus brush regression suites also succeeded. Native-only parity tests explicitly skip when the mandatory native property is absent; the direct release run is the evidence for actual JNI execution.
### Grouped discrete-layer dithering

With `wp.native.gen=true`, unfiltered discrete nibble/byte painting and removal now prepare selection masks in tile-aligned row bands and apply them through the existing Rust packed-plane writer. `welt.native.ditheredDiscrete=false` restores the original setter loop. This extends the existing masked-plane backend rather than adding another per-pixel JNI interface. Each eligible affected tile is edited once per stroke, using its established writable/undo and event mechanisms. Selected writes still count as setters even when stored values are unchanged.

The shared `Math.random()` stream stays in Java. Draws are consumed in the original row/column order, including empty cells in multi-tile bounds, zero/negative/NaN strengths and the `strength > 0.95f` short circuit. The single missing-tile path consumes no draws, and radius-zero pixel painting stays unchanged. Removal deliberately uses full brush strength; painting uses the current brush level. A package-owned DoubleSupplier constructor enables reproducible parity tests; the public constructor delegates to Math.random. No alternative production random generator or state capture is introduced.

Eligibility is checked before consuming draws: exact Dimension/Tile implementations, inhibited events, supported cached brushes, no filter, valid targets and a stable layer-default getter. Biome's default 255 and the base Layer default are supported. Custom default getters, custom tiles/dimensions/brushes, filtered/immediate-event painting and unsupported sizes retain the scalar path. Brushes may span up to 1024 by 1024 pixels. A reused band mask is at most 1024 by 128 bytes (128 KiB), not a whole-brush float/byte plane. The public masked-layer adapter now accepts an offset and stride so its buffer can include unused capacity or padding; the original exact-sized API remains compatible.

`DitheredDiscreteBenchmark` times 18 actual apply/remove strokes, random draws, grouped/scalar writes and event inhibition/release. World/brush creation, result hashing and validation are outside timing. Reproducible runs reset an injected java.util.Random stream before each trial and compare the complete worlds plus consumed draw counts. There are ten warm-up pairs (five for the large case), nine alternating trials and one caller, using JDK 17 and the release DLL. Fixture worlds contain 15 tiles with one missing tile. Results:

| Layer / radius | Java median | Grouped median | Median paired ratio (range) | Java allocated bytes per 18 strokes |
| --- | ---: | ---: | ---: | ---: |
| Biome / 127, reproducible RNG | 28.4225 ms | 23.1564 ms | 1.227x (1.086–1.246) | 1,784 / 1,784 |
| Nibble / 127, reproducible RNG | 28.5252 ms | 23.0268 ms | 1.236x (1.191–1.312) | 1,784 / 1,784 |
| Biome / 511, reproducible RNG | 572.2467 ms | 485.5074 ms | 1.248x (1.125–1.521) | 1,784 / 1,784 |
| Biome / 127, production Math.random | 28.5241 ms | 22.8521 ms | 1.259x (1.100–1.425) | 1,784 / 1,784 |

Radius-127 reproducible runs consume exactly 1,170,450 doubles per trial; radius 511 consumes 18,837,522. Production-global RNG runs cannot compare identical random outcomes and report the count as untracked; exact parity is established separately by the reproducible tests. These are complete discrete-paint batches, **not whole-editor or export gains**. Java random generation and mask selection remain part of the cost; further optimization is deferred.

Separate radius-127 processes retaining the painter and world measured post-GC heap of 16,268,096 / 16,663,360 bytes, direct-buffer memory of 0 / 32,816 bytes and sampled peak RSS of 128.70 / 129.05 MiB when only the grouped path initialized native support. With the release library preloaded in both processes, heap was 16,672,888 / 16,646,888 bytes, direct memory remained 0 / 32,816 bytes and RSS was 127.47 / 130.83 MiB. No heap or RSS reduction is claimed. The radius-127 band mask uses 32,640 bytes; the adapter's worker buffer uses 32,816 direct bytes. Buffers are reused after warm-up, avoiding a new allocation per stroke. RSS is sampled every 150 ms and includes initialization and warm-up.

Benchmark controls: `welt.benchmark.ditherLayer=biome|nibble`, `ditherRadius`, `ditherWarmups`, `ditherMode=compare|java|rust`, `ditherGlobalRandom=true` and `ditherPreload=true`. Direct `DitheredDiscreteParityTest` runs require `welt.test.requireDitheredDiscrete=true` and prove that the packed Rust writer executes. They cover whole apply/remove strokes, next random value and draw count, holes/borders, zero/negative/NaN/infinite strengths, threshold short circuits, large brushes, layer presence, event counts, undo/redo, custom setter/default callbacks, mutable filters, immediate events and padded mask regions. A preparation failure flushes the completed mask prefix before propagating the error. Direct release runs with -Xcheck:jni pass the eight new painter tests plus five existing masked-plane/paint regressions. Full GUI Maven compilation and masked/filtered/nibble painting regressions succeed; native-only tests explicitly skip without their mandatory property.
### Shared dithered-band backend: terrain and bit layers

`DitheredBrushBatch` now owns the common bounded mask preparation used by the discrete, terrain and bit-layer painters. Each painter owns its scratch independently; no shared mutable mask is introduced. The existing discrete path remains enabled as documented above. `welt.native.ditheredPaint=true` additionally enables terrain application and bit-layer application/removal when `wp.native.gen=true`, for supported brushes, exact Dimension/Tile types, inhibited events and no filters. **This additional flag is off by default:** production-RNG measurements do not establish a reliable overall gain for these painters. Terrain removal continues applying the original Java theme in its original order.

Terrain and bit painters' public constructors still use Math.random. Their package-owned test constructors accept a reproducible draw stream. Apply uses the current brush level; bit removal uses full brush strength. Missing single tiles, radius-zero pixel handling, draw order, threshold short circuits, NaN/negative strengths, layer presence, event handling and undo are preserved. BIT_PER_CHUNK still maps selected block coordinates to the corresponding 16-by-16 chunk flag; repeated selections in a chunk retain setter/event semantics. Unsupported subclasses and filtered/immediate-event paths use the scalar implementation. Preparation failures flush the completed pixel prefix before propagation, as in the existing discrete adapter.

The masked-plane adapter accepts stride/offset terrain buffers as well as layer buffers. Masks are prepared in tile-aligned bands, bounded to 128 KiB even for a 1024-by-1024 brush. Each selected tile is passed to the existing packed Rust writer once, with no per-pixel JNI and no new native ABI. The common preparation code replaces the previous duplicate private discrete helper; future changes to mask preparation and error handling have one implementation.

`DitheredPaintBenchmark` measures 18 actual strokes including draws, writes and event inhibition/release over the same 15-tile fixture with one hole. Terrain trials apply the chosen terrain twice; bit/chunk trials apply then remove. Fixture setup, brush setup and validation/hash reads are outside the timer. JDK 17, release DLL, ten warm-up pairs and nine alternating trials, single caller:

| Painter / radius / RNG | Java median | Grouped median | Median paired ratio (range) | Java allocated bytes |
| --- | ---: | ---: | ---: | ---: |
| Terrain / 127 / reproducible | 22.5059 ms | 22.0924 ms | 1.020x (0.985–1.215) | 1,064 / 1,064 |
| Bit / 127 / reproducible | 26.5128 ms | 23.7426 ms | 1.118x (1.087–1.173) | 1,784 / 1,784 |
| Chunk flag / 127 / reproducible | 27.0207 ms | 23.7221 ms | 1.167x (0.986–1.200) | 1,784 / 1,784 |
| Terrain / 127 / production Math.random | 22.5911 ms | 22.2432 ms | 1.016x (0.972–1.050) | 1,064 / 1,064 |
| Bit / 127 / production Math.random | 23.7414 ms | 24.6277 ms | 0.964x (0.820–1.032) | 1,784 / 1,784 |
| Chunk flag / 127 / production Math.random | 23.5510 ms | 22.5478 ms | 1.048x (0.972–1.059) | 1,784 / 1,784 |
| Chunk flag / 511 / reproducible, five warm-ups | 626.1394 ms | 449.4271 ms | 1.362x (1.160–1.474) | 1,784 / 1,784 |

Reproducible results and consumed draw counts match exactly (1,170,450 at radius 127 and 18,837,522 at radius 511). Global RNG outcomes are intentionally not compared as identical; exact draw-sequence parity is established separately. The production-RNG bit case is slower, and the small terrain/chunk gains include slower pairs. This port is optional backend coverage, **not a demonstrated speed optimization for the default editor**, and it is not a world export gain. No further tuning of these cases is undertaken in this step. The refactored discrete production-RNG batch measured 28.3795 / 24.6623 ms, paired ratio 1.144x (1.104–1.299); separate-process ratios vary and do not establish an isolated refactor speed factor.

Separate radius-127 processes with the release library preloaded, retaining one painter/world, measured:

| Painter | Post-GC heap Java / grouped | Direct buffers Java / grouped | Sampled peak RSS Java / grouped |
| --- | ---: | ---: | ---: |
| Terrain | 16,573,880 / 16,654,984 bytes | 0 / 32,816 bytes | 128.27 / 133.66 MiB |
| Bit | 16,359,104 / 16,444,696 bytes | 0 / 32,816 bytes | 127.40 / 129.27 MiB |

No memory reduction is claimed. The radius-127 band mask uses 32,640 bytes; helper/class initialization contributes fixed overhead, and direct scratch is reused per worker. RSS is sampled every 150 ms and includes startup and warm-up. When switching a painter between modes, its existing non-dither/filtered buffers may also remain retained.

Controls: `welt.benchmark.ditherPaint=terrain|bit|chunk`, `ditherPaintRadius`, `ditherPaintWarmups`, `ditherPaintMode=compare|java|rust`, `ditherPaintGlobal=true`, `ditherPaintPreload=true`. Direct parity requires `welt.test.requireDitheredPaint=true`; the tests prove native packed-writer execution and compare complete pixel/chunk values, next RNG value and draw counts, layer presence, bounds/holes, zero/negative/NaN/infinite strengths, large brushes, event counts, undo/redo, filtered and immediate-event fallbacks, unchanged theme removal and terrain mask padding. Sixteen direct tests pass with the release DLL and -Xcheck:jni: five new paint cases, eight discrete cases and three masked-plane regressions. Full GUI Maven compilation and masked/filtered/nibble painting regressions also pass; native-only tests explicitly skip when their mandatory properties are absent.

### Coordinate-aware composed height maps in fresh world generation

`welt.native.coordinateGraphGeneration=true` adds an optional WTGP v3 source to the existing WHIM v4 fresh-tile transaction when native generation is enabled. The flag remains off by default. It covers exact Constant/Noise/Sum/Difference/Product/Minimum/Maximum/Transforming height-map classes with transformations nested inside expressions. Simpler roots keep their existing specialised path. Unsupported classes, cyclic or overlarge graphs, invalid scales and non-finite sampling matrices retain Java fallback. The bounded post-order packet holds at most 64 nodes, with a 128-byte header and 96-byte records; child indices precede parents. No JNI ABI signature changes are required, and older libraries reject the new source version normally.

The Java compiler snapshots the actual stored affine matrix and effective noise seeds. Rust keeps one immutable expression/noise cache per worker, keyed by node records rather than changing tile coordinates. Integer translation uses wrapping subtraction; floating translation preserves float rounding; affine sampling preserves AWT's state-specific arithmetic and float conversion. Binary operand order, zero-product short circuits, signed zero, constants and seed changes retain Java semantics. The complete tile evaluates heights, quantises them, applies the theme and writes packed planes in one existing JNI transaction. Intermediate graph nodes do not allocate area-sized planes and final height samples stay inside reusable Rust scratch; Java applies the existing ordered tile planes once.

Profiling complete 16-tile creation with nested affine sources identified NoiseHeightMap.getValue as the dominant sampled source cost, alongside Java terrain/water writes and layer-map lookups. JDK 17, release DLL, ten warm-up pairs and nine alternating trials measured:

| Complete world creation source | Java median | Rust median | Median paired ratio (range) | Java / Rust thread allocations |
| --- | ---: | ---: | ---: | ---: |
| Nested affine expressions | 168.419 ms | 146.538 ms | 1.149x (1.010–1.743) | 2,283,104 / 2,408,672 bytes |
| Nested integer translation | 128.857 ms | 116.614 ms | 1.131x (0.962–1.468) | 2,019,680 / 2,146,784 bytes |

A repeat affine series after the Maven build completed measured 117.514 / 93.405 ms, median paired ratio 1.255x (1.091–1.672), with the same allocations and checksum. The difference between series confirms that absolute times depend on the current machine load; neither series is an export benchmark.

Both runs produce identical complete-world checksums and execute one native transaction per tile. These are whole fresh-world creation measurements including sampling, storage, theme and dimension insertion, not export or whole-editor gains. Additional packet metadata slightly increases Java allocations; no memory reduction is claimed.

Separate affine-source processes retaining the final 16-tile world measured post-GC heap of 13,086,248 / 13,361,056 bytes, direct-buffer memory of 0 / 312,716 bytes and sampled peak RSS of 145.40 / 152.02 MiB (Java / Rust). RSS includes startup and warm-up and is sampled every 150 ms; only the Rust process initializes this native path. Separate-process times vary substantially and are not substituted for alternating paired speed ratios. Java/Rust memory equality or improvement is not established. Use `welt.benchmark.creationMemory=true` with standalone `java` or `rust` modes to retain the final world and print heap/direct measurements.

`CoordinateHeightMapGenerationParityTest` requires `welt.test.requireCoordinateGraph=true`. Release JNI checks compare raw double bits before quantisation, all tile planes, custom chunk layers and the next Java random value. They cover both binary operand orders, affine and translation domains, negative and extreme coordinates, large offsets, nested transforms, seed/child changes, unsupported/cyclic/singular inputs, invalid-packet rejection without native buffer writes, matrix-copy isolation and two workers reusing different graphs. Thirteen direct generation tests pass, including the six existing procedural regression cases; three scoped Rust tests pass in release. Enablement remains opt-in while broader configurations are evaluated.

### Nested deformation in the coordinate-aware generation transaction

The optional `welt.native.coordinateGraphGeneration=true` route now compiles DisplacementHeightMap nodes at arbitrary supported expression positions, including deformed bases, transformed angle/distance controls, transformations around deformation and multiple successive deformations. It retains the bounded WTGP v3 packet and one WHIM transaction per tile. Opcode 9 stores base and angle child indices at record offsets 4 and 8 and the distance child at 40; all three must precede the node. Opcode 10 additionally stores JVM-prepared sine/cosine at offsets 48 and 56 for a constant angle. No new JNI entry point or intermediate Java height/coordinate plane is added.

Displacement converts integer input to float before either control, samples angle before distance and converts the resulting coordinates back to float before sampling the base. Constant angles use Math.sin/Math.cos once during Java program preparation, preserving the JVM's large-argument behavior. Dynamic angles outside +/-1,048,576 or non-finite coordinates reject before the transaction writes source samples or packed planes. The older displacement evaluator now rejects these angles before writing caller output as well. Complete Java fallback retains heights, theme and shared random state. This bounded native route does not claim support for every possible dynamic angle or every custom height-map class.

A 16-tile nested-deformation fixture includes a deformed noise/composite base, an affine angle-control map, a composite distance-control map and outer arithmetic. Before porting, complete Java creation measured 209.161 ms with JFR recording; the largest execution-sample categories were NoiseHeightMap.getValue (179), Tile.setTerrain (52), StringLatin1.hashCode (31), Tile.layerDataChanged (20) and HashMap.getNode (20). Sample counts are not wall-time percentages. Release Rust, JDK 17, ten warm-up pairs and nine alternating measured pairs subsequently gave:

| Complete nested world creation | Java median | Rust median | Median paired ratio (range) | Java / Rust caller allocations |
| --- | ---: | ---: | ---: | ---: |
| Initial alternating series | 209.154 ms | 200.252 ms | 1.037x (1.005–1.820) | 2,283,104 / 2,419,168 bytes |
| Repeat with generation counters | 144.679 ms | 127.973 ms | 1.137x (0.877–1.180) | 2,283,104 / 2,419,424 bytes |

Complete-world checksums match (6062425023507833949), with 464 native transactions across warm-up and measurement, exactly one per tile. The counters accumulated 35.543 ms preparation, 3,765.890 ms native transaction and 45.674 ms grouped application. Native time includes height evaluation, quantisation and theme; it is not a Perlin-only measurement. The initial gain is small and the repeat contains slower Rust pairs, so the feature remains optional. These measurements cover fresh world creation, not export or overall editor performance.

Separate processes retaining the final world measured post-GC heap of 13,056,656 / 13,387,376 bytes, direct buffers of 0 / 313,388 bytes and peak RSS of 141.27 / 164.38 MiB (Java / Rust). Heap/caller-allocation counters exclude Rust-owned caches; RSS includes the native library, startup and warm-up and was sampled every 150 ms. No memory improvement is claimed. Standalone-process speed measurements are not used to replace alternating ratios.

Seventeen release-DLL Java parity cases pass with -Xcheck:jni, including raw source double bits, all final tile planes and the next Java random value. New cases cover nested deformation, both binary operand orders, large coordinates, negative distance, transformed controls, live control/base changes, huge constant and dynamic angles, invalid third-child rejection with an unchanged frame/cache, and two workers switching among three different graph shapes. All 76 welt-gen unit tests pass in release, including the new fixed-angle domain and old/new invalid-program checks. The default Java fallback remains available.

### Compact vanilla structures after project reload

Enable `wp.native.gen=true`, `welt.native.structure=true` and `welt.native.structureProjects=true` to compact supported Structure objects after historical Java deserialization. The project flag is off by default: retained memory improves on the measured dense library, while opening takes additional work. Java first reads the unchanged project fields, prepares palette IDs and one bounded position/state snapshot, then calls Rust once per object. Rust chooses dense or sparse storage using the same builder as `.nbt` import. Editor material/mask reads require no JNI. There is no retained worker-sized copy of the snapshot.

WSPR input ABI v1 uses a 32-byte little-endian header (magic 0x52505357, version, record count, three Java-axis dimensions, palette count, reserved zero) and 16-byte signed x/y/z/state records. Output uses the existing WSTR v1 storage header with an empty NBT suffix. Limits remain 262,144 records and 65,535 palette entries. Sparse storage preserves negative and out-of-volume coordinates. Identity-based palette preparation preserves custom material instances/properties and explicit air. Empty maps, null keys/materials, custom map/point/Structure classes, invalid metadata, absent native symbols and unsupported inputs retain the historical route. Only successful validated packing releases the original map.

The six historical Structure fields and serialVersionUID remain unchanged. The private map field becomes assignable so it can be released after reload; its serialized type/name are unchanged. Compatible saving still reconstructs the historical map. Entities, block entities, attributes, offsets and unknown root metadata keep their Java representations. Compaction does not remove the cost of initial Java object deserialization or the temporary expansion needed for old-compatible saving.

`StructureLoadBenchmark` supports `welt.benchmark.structureOperation=reload` for complete in-memory GZIP/ObjectInputStream library reopening, native packing and storage installation. Fixture creation and complete material/mask/metadata validation are outside timing. `welt.benchmark.structurePreload=true` loads the release library in both standalone memory processes. JDK 17, release Rust, ten warm-up pairs and nine alternating trials, four 24-cubed objects:

| Library / reopening series | Java median | Compact median | Median paired ratio (range) | Java / compact caller allocations |
| --- | ---: | ---: | ---: | ---: |
| Dense | 29.891 ms | 35.262 ms | 0.861x (0.758–1.212) | 12,800,592 / 13,799,056 bytes |
| Dense repeat with phase counters | 31.037 ms | 32.498 ms | 0.919x (0.689–1.082) | 12,800,592 / 13,799,056 bytes |
| Sparse, mask 63 | 1.275 ms | 1.487 ms | 0.732x (0.466–1.275) | 384,632 / 445,944 bytes |

Each series confirms 76 successful object transactions across warm-up and measurement and validates the complete library. Reopening is slower in these alternating series. The profile counters accumulated 39.283 ms Java snapshot preparation, 33.984 ms JNI packing/return and 1.651 ms final compact-storage installation over 76 successful dense-object calls. These accumulated phase durations include warm-up; they are not a speed ratio or measurements of the entire World2 project/editor. The initial JFR recording was too short to provide a useful deserialization hotspot distribution; its samples included fixture validation and startup, so no CPU percentage is inferred from them.

Separate dense processes retaining four objects, with the release library preloaded in both, measured post-GC heap of 13,477,056 / 9,859,080 bytes (Java / compact), about 27% lower total heap for this fixture. Compact index storage totals 55,296 bytes. Sampled peak RSS was 280.75 / 280.03 MiB; no meaningful peak-process improvement is established. RSS includes startup and warm-up and was sampled every 150 ms. Standalone times are not used as paired speed evidence. GZIP streams are in memory, so disk and other world-project contents are excluded. Sparse compact storage totals 22,080 bytes in the sparse trial; no whole-editor memory reduction is claimed.

Fifteen direct Java parity tests pass against the release DLL with -Xcheck:jni, including the nine original structure-load cases. New coverage compares dense/sparse reloads, complete metadata and entities, air masks, custom/wide palettes, extreme coordinates, clone behavior, compatible resaving, null/custom-map fallback, shared object identity, concurrent readers and malformed snapshots without input mutation. The compiled historical Structure fixture reads new saves and writes streams accepted by the new reader. All 27 welt-nbt unit tests pass in release, including shared-builder regressions, palette boundaries, sparse extreme coordinates and truncated/invalid snapshot rejection. Core Maven compilation/tests also pass; mandatory native project tests skip when their explicit property is absent. Direct native tests require `welt.test.requireStructureProjects=true`. Use `welt.native.structureProjectProfile=true` for the optional phase counters.

### Compact BO2 project storage with preserved branch metadata

`wp.native.gen=true` plus `welt.native.bo2Projects=true` enables optional compaction after BO2 project deserialization. The flag is off by default: the measured library retains less heap and its block sweeps become faster, but reopening has no stable speed gain. BO2 text loading keeps its existing route. BO3 random specifications and custom specifications retain Java storage.

The adapter accepts ordinary HashMap/Point3i/Bo2BlockSpec entries with the historical key/coordinate identity and non-null materials, at most 262,144 records and 65,535 distinct materials. One WSPR snapshot per object normalizes positions by the source origin; the existing Rust coordinate-storage builder produces dense/sparse WSTR indices. The same primitive material plane is shared with vanilla structures. No new JNI entry point or Rust storage implementation is added. Missing symbols, unsupported map/specification shapes and malformed deferred data leave the original Java map in place.

An immutable integer coordinate array retains the exact order observed in that deserialized map, and copied branch arrays preserve historical branches. Editor masks, materials and visitation use Java primitive arrays and the existing palette with no JNI per block. Signed origin arithmetic preserves integer wrapping, including cloned origin changes. Absent material queries retain the JVM-generated NullPointerException. Clone instances share immutable compact storage. Compatibility saving rebuilds ordinary Point3i/Bo2BlockSpec entries and writes the seven historical fields with serialVersionUID 1. Deserialization runs the original version/attribute migrations before packing. The compiled pre-change BO2 class reads new saves and writes projects accepted by this reader. Java HashMap serialization itself does not promise the pre-save visitation order; the compact representation preserves the order observed after deserialization, including early visitor termination.

`Bo2ProjectBenchmark` measures reopening a complete in-memory GZIP/ObjectInputStream library, including snapshot preparation, JNI and compact installation. `welt.benchmark.bo2ProjectOperation=access` instead prepares/reopens the library outside the timer and measures a complete materials/masks/visitor sweep over it. Fixture preparation and equivalence checks are outside timing. JDK 17, release native library, twenty warm-up pairs and nine alternating trials, four 24-cubed objects:

| Operation / fixture | Java median | Compact median | Median paired ratio (range) | Java / compact caller allocations |
| --- | ---: | ---: | ---: | ---: |
| Dense reopening | 133.760 ms | 143.225 ms | 1.022x (0.759–1.575) | 25,366,136 / 27,581,368 bytes |
| Sparse reopening | 6.699 ms | 6.467 ms | 0.933x (0.561–1.759) | 1,643,416 / 1,910,296 bytes |
| Complete dense library sweep | 8.988 ms | 1.739 ms | 5.447x (2.540–11.776) | 3,317,928 / 663,656 bytes |

Each series asserts exactly 116 successful native object transactions across warm-up and measurement. Reopening ratios vary and do not establish an overall opening speedup; median independent times can differ from the median paired ratio. Access excludes opening and validates every material/mask plus visited coordinates/materials. The large access gain applies to this complete library sweep, not overall editor FPS or Minecraft export. The initial Java baseline measured 144.491 ms with JFR; its largest sample category was Inflater.inflate (10 samples), alongside validation/visitation and startup. This short distribution does not establish CPU percentages, and Java decompression/deserialization remain part of reopening.

Separate dense processes retaining four reopened objects, with the release library preloaded in both, measured post-GC heap of 16,930,824 / 12,545,184 bytes, about 26% less for this fixture. Peak RSS was 307.05 / 295.80 MiB, sampled every 150 ms and including startup, warm-up and validation. RSS varies with GC/system state; these figures do not establish a whole-editor peak-memory reduction. Native index storage alone excludes the retained coordinate-order and branch arrays; total post-GC heap includes them. Reopening caller allocation increases because the original map/specifications must first be deserialized before packing. Compatible saving still temporarily expands the map.

Eighteen direct Java parity cases pass with -Xcheck:jni: six new BO2 project cases, six existing BO2 text-load cases and six vanilla-structure project cases sharing the coordinate ABI. They cover dense/sparse materials, branches, metadata, clones, historical streams in both directions, signed/extreme origins, absent-material exceptions, observed callback order and early termination, custom-spec/map fallback, shared object identity and concurrent readers. Core Maven compilation/tests pass; mandatory native project cases require `welt.test.requireBo2Projects=true`. The storage builder reuses the release-tested WSPR/WSTR implementation. Controls include `welt.benchmark.bo2ProjectSide`, `bo2ProjectObjects`, `bo2ProjectWarmups`, `bo2ProjectSparse` and `bo2ProjectPreload=true`.

### BO3 project coordinate indices without changing random specifications

`wp.native.gen=true` and `welt.native.bo3Projects=true` enable optional coordinate-map compaction after BO3 project deserialization. The flag remains off by default. Original Bo3BlockSpec instances remain in Java, including RandomBlock alternatives, their shared RNG and tile entities. Native preparation reads coordinates and assigns opaque specification IDs; it never calls getMaterial or getTileEntities. One existing JNI snapshot transaction per supported object builds the index. Subsequent masks, material reads, visitors and entity enumeration make no JNI calls.

`CompactCoordinateIndex` now owns the common immutable dense/sparse coordinate lookup used by StructureCompactBlocks and BO3. Materials and specifications remain separate from geometry. WSPR input v2 extends opaque IDs to 262,144 entries; dense output uses four-byte indices above 65,535. WSPR v1 material limits are unchanged. Output keeps the existing WSTR header with an explicit stride; the coordinate reader supports one-, two- and four-byte indices. Older native libraries reject WSPR v2 and retain Java storage. Unsupported map/specification/key shapes, malformed deferred metadata and unavailable symbols also retain the original map. A 65,536-specification Java fixture exercises four-byte indices directly; Rust boundary tests cover IDs through the maximum supported value.

The ordered Java specification array retains the original map's observed visitation/entity order and object identities. Each material query still invokes the original specification, preserving draw count, chance priority and fallback behavior. Masks and compaction consume no random draws. Clone instances share the same specifications as before, while origin/dimension fields retain their original clone behavior. Signed origin changes preserve wrapped integer mapping. Historical saving rebuilds a coordinate map referencing the same specifications and writes the seven original fields with serialVersionUID 1; transient entity caches remain transient. The compiled pre-change BO3 class reads new saves and writes streams accepted by the new reader.

`Bo3ProjectBenchmark` reopens an entire in-memory compressed library of four dense 24-cubed plain BO3 objects. Source-file fixture creation and equivalence checks are outside timing. Access mode measures a complete material/mask/visitor sweep after reopening outside the timer. Rust release, JDK 17, twenty warm-up pairs and nine alternating trials:

| Operation | Java median | Compact median | Median paired ratio (range) | Java / compact caller allocations |
| --- | ---: | ---: | ---: | ---: |
| Library reopening | 146.750 ms | 155.430 ms | 0.951x (0.666–1.216) | 29,900,224 / 31,228,864 bytes |
| Complete library block sweep | 7.626 ms | 5.889 ms | 1.154x (0.565–2.686) | 663,720 / 663,656 bytes |

Each series asserts 116 successful object transactions across warm-up and measurement and equal full-library masks/materials/visited coordinates. Reopening is slower in the measured paired series. The access result varies substantially and includes slower compact pairs; no stable overall editor gain is claimed. These figures describe this library operation, not full world-project opening, editor FPS or Minecraft export. The benchmark fixture uses plain blocks; random/entity fidelity is checked separately.

Separate processes with the release library preloaded in both and four reopened objects retained measured post-GC heap of 17,038,136 / 15,033,064 bytes (Java / compact), about 12% less for this fixture. Sampled peak RSS was 311.79 / 304.19 MiB; samples include startup, warm-up and validation and occur every 150 ms. Peak results vary with GC/system state. Keeping the original specifications limits the saving compared with replacing every per-block object, but avoids changing random and entity behavior. Java decompression/deserialization and temporary snapshot allocation remain part of reopening; compatible saving still temporarily reconstructs the map.

Thirty-nine direct release-DLL Java tests pass with -Xcheck:jni, including seven new BO3 project cases and regressions for BO3 random blocks, BO2 projects/text loading and vanilla structures. New tests verify exact random sequences and the next draw, no draws during packing/masks, early visitor termination, entities, clones, missing-coordinate exceptions, shared project identities, large opaque IDs, historical streams in both directions, custom map/spec fallback and extreme signed origins. All 28 welt-nbt tests pass in release, including unchanged material limits and wide opaque indices. Core Maven compilation/tests pass; mandatory BO3 tests require `welt.test.requireBo3Projects=true`. Benchmark controls include `welt.benchmark.bo3ProjectSide`, `bo3ProjectObjects`, `bo3ProjectWarmups`, `bo3ProjectOperation=access` and `bo3ProjectPreload=true`.

### Combined BO2 text parsing and compact source storage

BO2 sources are imported by a combined transaction by default (`-Dwelt.native.bo2CompactLoad=false` keeps the Java block maps). Loading takes as long as with the plain native parser, but a loaded library retains about a quarter less heap and complete block sweeps are about twice as fast. Rust parses text, retains source records/metadata bounds, assigns first-occurrence numeric material-pair IDs and builds the coordinate index within one JNI call per source object. Java resolves each palette pair once, prepares callback/branch arrays and constructs the existing object/theme attributes. It creates no per-block Bo2BlockSpec objects on this path. A temporary Point3i-to-source-ordinal map retains Java HashMap traversal preparation; that temporary map is released after construction. Constructor connectivity inference uses the final compact representation.

WBO2 output v2 has an 80-byte header, original 32-byte source-order records, original metadata spans, eight-byte block-ID/data palette pairs and an appended WSTR coordinate transaction. Existing header offsets remain, with records starting at 80; words at 64/68 identify the palette range/count, and 72/76 identify the index range/size. Bounds include all source records and coordinate duplicates retain the last material/branch. The palette includes overwritten material pairs so Java still validates them. Coordinates normalize with wrapped integer subtraction from source minima. Palette IDs use the shared bounded WSPR v2 builder; large palettes can use four-byte indices. Source/record limits retain the original parser limits. Absent new native symbols use the original WBO2 v1 import; unsupported/malformed sources use Java parsing with its exceptions.

The final object shares the existing Bo2CompactBlocks implementation with project reloads. Materials/masks/visitors make no further JNI calls. Clones, branches, attributes, source bounds, signed coordinates and compatible historical saving retain their existing semantics. The private historical constructor remains available, and the serialized fields/UID are unchanged.

`Bo2LoadBenchmark` can compare the existing native parser with the combined importer using `welt.benchmark.bo2NativeBaseline=true` and `welt.benchmark.bo2CompactLoad=true`. Both sides use Rust text parsing, so the figures below isolate the additional compact-storage path rather than crediting it with the earlier parser port. Release DLL, JDK 17, twenty warm-up pairs and nine alternating trials, four dense 24-cubed objects:

| Complete operation | Existing native-parser storage | Combined compact storage | Median paired ratio (range) | Existing / combined caller allocations |
| --- | ---: | ---: | ---: | ---: |
| Source library import | 5.767 ms | 11.348 ms | 0.510x (0.479–0.614) | 9,524,224 / 9,683,872 bytes |
| Complete library material/mask sweep after loading | 0.665 ms | 0.447 ms | 1.488x (1.130–1.681) | 331,776 / 331,776 bytes |

Each series verifies 232 total parser transactions across both modes and exactly one successful combined transaction per compact object. Fixture creation, validation and access-mode loading are outside the relevant timers. The combined importer is slower; no source-import speed gain is claimed. The complete material/mask sweep excludes loading and visitation and is not whole-editor or export performance. The initial existing-parser baseline with JFR measured 14.811 ms; it is not substituted for alternating paired evidence. Rust adds index construction/sorting and Java still prepares callback ordering; these structural costs remain in this experimental route.

Separate processes holding four loaded objects measured post-GC heap of 15,099,624 / 10,674,320 bytes, about 29% less for this fixture, and sampled peak RSS of 249.36 / 236.25 MiB (existing / combined). Both modes initialize the release native parser; RSS includes startup, warm-up and validation and is sampled every 150 ms. The persistent saving comes from removing per-block map/specification objects, while temporary callback preparation and the combined frame remain part of import allocation. No global editor peak-memory reduction is established.

Forty-four direct release-DLL Java parity cases pass with -Xcheck:jni, including five new combined-source cases and the existing object/project regressions. New coverage verifies dense/sparse blocks, metadata, all branches, source bounds, last-wins duplicates, clones, compatible saving, connecting materials, wrapped extreme coordinates, original malformed-input exceptions and independent workers. Two release Rust transaction tests verify combined frame/palette/index bounds and unsupported-source rejection. Core Maven compilation/tests pass. Mandatory direct source tests require `welt.test.requireBo2CompactLoad=true`.

### FastNoiseLite inside coordinate-aware generation expressions

The optional `welt.native.coordinateGraphGeneration=true` source program now accepts FastNoiseLiteHeightMap leaves inside supported arithmetic, translation, affine transformation and successive displacement expressions. The original Perlin implementation and its local parallel changes are preserved. FastNoiseLite remains a user-selected noise source; existing Perlin worlds keep their original noise behavior. The same WHIM fresh-tile transaction handles sampling, quantisation, theme and grouped plane installation, with one JNI call per tile and no per-noise/per-block calls or Java intermediate height planes.

WTGP v3 opcode 11 records height and prepared frequency at offsets 16/24, effective seed at 32, octaves at 40 and Java noise/fractal enum codes at 44/48. Configuration supports six noise types and None/FBm/Ridged/PingPong fractals, one to ten octaves, lacunarity 2 and gain .5. Java prepares frequency using its original large-blob constant and scale arithmetic; Rust converts it to float once. Effective seeds preserve Java long wrapping and final int truncation. Integer coordinates convert to float before sampling, and normalisation remains float arithmetic before double height multiplication. Worker program caches own configured noise generators and invalidate on record changes. Zero frequency, including double-scale overflow/float underflow, preserves Java's uniform sampling; non-finite float frequencies and unsupported graphs retain Java fallback. Older libraries reject the new node normally.

Complete 16-tile world creation with a transformed FastNoiseLite base and transformed/composed FNL displacement controls was profiled before porting. Java's largest JFR execution-sample categories were FastNoiseLite.GradCoord (86), Tile.setTerrain (50), HashMap.getNode (46), Tile.layerDataChanged (26), GenFractalFBm (25) and GenNoiseSingle (23). These sample counts are not wall-time percentages. Release Rust, JDK 17, ten warm-up pairs and nine alternating trials measured Java/compact-native medians of 160.945 / 154.396 ms, median paired ratio 1.036x (0.861–1.234), with caller allocations of 2,283,104 / 2,410,208 bytes. All created-world hashes match (-1531892713127865121), with 464 native transactions over warm-up and measurement, exactly one per tile.

The gain is small and the paired range includes slower Rust trials. These are complete fresh-world creation figures, not noise-kernel, Minecraft export or whole-editor gains. The route remains opt-in. Separate processes retaining the last 16-tile world measured post-GC heap of 13,086,296 / 13,374,848 bytes, direct buffers of 0 / 312,812 bytes and sampled peak RSS of 140.51 / 155.11 MiB (Java / native). RSS includes startup and warm-up, is sampled every 150 ms and only the native process initializes this path. No memory reduction is claimed; metadata and worker caches add fixed overhead.

Twenty direct release-DLL generation parity tests pass with -Xcheck:jni. New cases compare exact raw double bits before height quantisation, every tile plane and the next Java random value for all 24 noise/fractal combinations, mixed Perlin/FNL operands, transformed displacement controls, seed/height/scale/octave/type changes, extreme coordinates/offsets, zero frequency and non-finite-frequency fallback. Two workers switch among four graph shapes including FNL. All 78 welt-gen unit tests pass in release, including enum validation without corrupting the previous cache and integer/float entry-domain equivalence. Core Maven compilation/tests pass; native-only generation cases require `welt.test.requireCoordinateGraph=true`.

### Linear bands and Mandelbrot inside coordinate-aware tile generation

The optional `welt.native.coordinateGraphGeneration=true` program now accepts linear BandedHeightMap and MandelbrotHeightMap leaves inside supported transforms, arithmetic and deformation. WTGP v3 opcode 12 stores the two endpoint heights at 16/24, segment lengths at 40/44 and zero at 48; opcode 13 selects Mandelbrot. Positive non-overflowing segment lengths and finite endpoint heights are required. Java's float coordinate conversion and negative modulo/float division arithmetic are preserved for bands. Mandelbrot retains the original separate float operations and 255-iteration limit. Both stay within the existing per-worker source program and one WHIM JNI transaction per tile.

Smooth bands retain Java fallback. Experiments with native cosine differed from Java by one raw-double bit; that candidate was removed rather than activating an inexact source expression. The compiler and native reader both reject smooth-band records. This remains an uncovered native case, not a completed smooth-band port. Existing simpler standalone shape paths are unchanged, and the parallel changes in height_map_tree.rs remain untouched.

Complete creation of sixteen tiles combining an affine linear-band source with an affine Mandelbrot source, release Rust and JDK 17, ten warm-up pairs and nine alternating trials, measured Java/native medians of 126.193 / 131.537 ms, median paired ratio 0.948x (0.887–1.096), and caller allocations of 2,283,104 / 2,402,528 bytes. All complete-world hashes match (-7400801929894441055); 464 native transactions include warm-up and measurement, exactly one per tile. This route is slower on the measured operation and remains opt-in. The earlier profiled smooth-band fixture is a different source and is not used as speed evidence for the linear fixture. No export or overall editor gain is claimed.

Separate processes retaining the final sixteen-tile world measured post-GC heap of 13,043,928 / 13,356,272 bytes and direct buffers of 0 / 312,332 bytes (Java / native). Peak RSS was 171.57 / 147.92 MiB, sampled every 150 ms and including startup/warm-up; the heap and direct-buffer measurements do not show a memory saving, and the separate process peak is not a whole-editor memory claim.

Twenty-two direct release-DLL generation cases pass with -Xcheck:jni. New cases compare raw source double bits, every tile plane and the next random draw for linear bands, negative/large offsets, large segment lengths, transformed/deformed Mandelbrot and their combined source. Smooth/invalid band configurations keep Java fallback; two workers alternate five source shapes. All 80 welt-gen unit tests pass in release, including negative band modulo, Mandelbrot limits and smooth-record rejection without corrupting the worker cache. Core Maven compilation/tests pass. Mandatory direct cases require `welt.test.requireCoordinateGraph=true`.

### Grouped source metadata during complete world scaling

ScalingTileAccess now reads nearest-source water/terrain metadata under one plain-tile lock per consecutive Y run, instead of locking for every output pixel. Source-map lookups retain their original X-major traversal/query order, including cached tile coordinates. Missing-source active masks and per-chunk missing counts are updated over the same runs; interpolation-neighbour bounds retain their original arithmetic. Custom tile classes still reject the native adapter before grouped writes. The existing Rust resampling transaction, grouped destination application, layer behavior and undo mechanisms are unchanged. No new JNI call or worker buffer is introduced.

ScalingParityTest now includes missing-source runs at scales .5, 1.3 and 2, in addition to the original complete-plane, parallel-worker, mixed-height-format/per-chunk-layer and undo checks. Four direct release-DLL cases pass and the core Maven build/tests pass. The existing complete rescaling fixture has four source tiles and sixteen destination tiles, one caller, six warm-ups per mode and seven alternating measured rounds.

A warmed complete Java/native comparison measured 287.220 / 79.568 ms and 33,487,512 / 2,711,384 caller-allocated bytes. This large Java/native difference mostly belongs to the existing native scaling path and is **not attributed to the metadata-lock change**. Separate runs using an isolated compiled pre-change ScalingTileAccess and the current implementation measured native medians of 84.825 / 79.852 ms, caller allocations of 2,791,688 / 2,779,256 bytes, post-GC heap of 14,224,656 / 14,246,280 bytes and direct memory of 262,144 bytes in both. These old/new process runs are not alternating paired evidence and do not establish a causal speed factor; their result is consistent with a small change rather than a new several-fold optimization.

The old/new isolated process RSS observations were 158,597,120 / 162,660,352 bytes after measurement and GC. They are end-of-run resident readings, not peak samples. No retained-heap, direct-buffer or process-memory reduction is claimed. `welt.benchmark.scalingMemory=true` retains the output and prints post-GC heap/direct memory; the default legacy heap reading still includes pending garbage. The initial JFR-enabled native baseline is excluded from old/new speed claims because recording changes its timing conditions.

### Swing rotation labels after the docking migration

Palette Show/Solo headings and the paint dialog opacity heading now use the local Swing RotatableLabel instead of JideLabel. The form descriptor and generated dialog source use the same component. Horizontal labels retain the installed look-and-feel delegate; vertical labels use a per-component BasicLabelUI with reusable layout rectangles, quarter-turn text/icon painting and swapped preferred dimensions. Orientation and rotation changes notify property listeners and repaint; orientation changes also revalidate layout. HTML size constraints follow the rotated text axis.

RotatableLabelTest compares rendered pixels and preferred sizes against the existing basic JIDE label delegate for both rotation directions, enabled/disabled text, asymmetric insets, mnemonics, HTML, icons and clipping. It also verifies horizontal delegate restoration after orientation/look-and-feel updates. The docking integration smoke test uses the replacement label. These are component checks; they do not establish whole-editor speed or memory savings. The open-source jide-oss dependency remains for checkbox trees, tri-state controls and look-and-feel integration; commercial docking is already replaced by Modern Docking.

Validation: the WPGUI reactor build passes. All ten targeted tests pass with -Pwelt-docking-tests, including real application/world opening and panel layout restoration under the isolated APPDATA configuration. No tests are skipped in that run.

### Swing three-state object attribute controls

TristateCheckBox and TristateButtonModel now extend Swing JCheckBox and ToggleButtonModel directly. The editor retains unselected/selected/mixed values, selected semantics for mixed values, the three-state click cycle, binary mode, disabled/armed/pressed handling, and the historical change/item/action event order. Leaving mixed still emits the expected item event even when the resulting value is selected. Mixed rendering uses the installed Swing checkbox border and an explicit dash, with a cached per-component painter; ordinary states retain the normal look-and-feel icon and custom supplied icons. Look-and-feel updates rebuild the mixed icon. No JNI call is involved in these UI controls.

TristateCheckBoxTest compares 10,000 deterministic model operations and event sequences against the prior JIDE implementation, exercises click and keyboard cycles, and checks the mixed indicator and size restoration under Metal and Nimbus. TristateObjectAttributesTest opens the actual object-attribute dialog in an isolated application/world: accepting mixed values preserves each object's existing foundation attribute; choosing either value applies it to both objects; single-object editing stays binary. The fixture initializes plugins and the application because the single-object dialog also creates its existing preview panel. Dynmap reports missing model/texture resources in the isolated fixture; these tests verify attribute editing, not preview fidelity.

The WPGUI reactor build passes with -Pwelt-docking-tests. All fifteen targeted component, object-attribute and docking/application tests pass without skips. No whole-editor speed or memory gain is claimed. jide-oss remains for checkbox trees and look-and-feel integration. World/project file serialization and the parallel backend modifications are unchanged.

### Swing checked tree for custom-item import

The custom-item import dialog and its form now use the local Swing CheckBoxTree, CheckBoxTreeCellRenderer and CheckBoxTreeSelectionModel. Ordinary row selection remains separate from checked branches, allowing arrow-key navigation and space-key toggling. Mouse toggling remains limited to the checkbox region; branch expansion still uses JTree. Disabled trees reject checking actions. The renderer reuses a Swing three-state checkbox and delegates existing item names and icons to CustomItemsTreeCellRenderer.

Checked paths form an antichain: complete sibling selections collapse to their parent; unchecking a descendant splits only its checked ancestor chain and keeps other subtrees compact. Direct path queries retain their historical meaning; explicit ancestor-aware queries include descendants. Removing a partial branch directly remains a no-op, matching the JIDE reference. Toggling a partial branch checks the whole branch. Model changes prune invalid paths. Rendering queries inspect existing selection storage without allocating selection lists. Empty import selection returns an empty list and disables confirmation.

CheckBoxTreeTest compares checked coverage and partial branches against an initialized JIDE tree over 2,000 deterministic operations, verifies ancestor splitting/model changes, and exercises checkbox clicks, keyboard toggling, disabled controls and UI updates. ImportCustomItemsSwingTest opens the real dialog with two custom terrains, verifies exact selected-item lists and confirmation state through partial/empty/full selection, and preserves selection through UI updates. The WPGUI reactor build and all nineteen targeted import/component/docking/application tests pass with -Pwelt-docking-tests, without skips. No whole-editor speed or memory gain is claimed. JIDE widget dependencies have been removed from production import, palette and object-attribute controls; look-and-feel integration still uses jide-oss.

### Production runtime without JIDE

Main now installs the selected Swing look and feel directly. The JIDE extension installation, obsolete commercial docking focus workaround and unused JideTabbedPane colour override have been removed. WPGUI's jide-oss dependency is test-scoped, providing the historical implementations required by component parity tests without exposing them to the production runtime. Serialized legacy layout fields remain supported; their names do not require JIDE classes.

The nineteen targeted Swing/import/docking/application tests pass. Four additional JVM runs, with every JIDE jar removed from their classpath, pass ten application/docking/import/object-attribute checks. AppDockingIntegrationTest supports welt.test.requireNoJide=true: it asserts that JideLabel, LookAndFeelFactory and commercial DockingManager classes are unavailable before opening a world and restoring tool panels. This explicit absence check passes.

Packaging WPGUI and its reactor dependencies succeeds. Maven dependency:build-classpath with -DincludeScope=runtime resolves 43 runtime entries and no JIDE jar. Note that the plugin's scope property is includeScope, not mdep.includeScope; omitting the correct property includes test dependencies and cannot prove runtime exclusion. The produced WPGUI jar also passes the real-world opening/panel restoration test using these resolved runtime jars, test support classes and JUnit only; production target/classes directories are excluded from that verification. Configuration remains isolated through the docking test profile. No whole-editor performance or memory gain is claimed for the dependency removal.

### Legacy schematic snapshots and editor material classification

Schematic now exposes the existing compact snapshot/transform capabilities. Java prepares distinct legacy states and transforms their Material palette once; one JNI call decodes Blocks/Data/AddBlocks into an owned packed plane while composing rotations/mirrors in Rust. The original low-byte mask rule is retained: a zero Blocks byte is absent even if AddBlocks makes the numerical ID nonzero. Metadata nibbles, extended IDs, one/two-byte palettes, live array edits, dimensions, attributes, entity/tile-entity NBT and project serialization retain Java behavior. Snapshot palette preparation is reused per Java worker; invalid/uncovered inputs and missing symbols retain Java traversal. The existing objectSnapshots/objectTransforms flags control this path.

Material classification has a separate data route: Rust scans legacy planes in the original Z/X/Y order and returns only first-encounter state IDs. A per-native-worker 8 KiB bitset and reusable state vector replace a temporary voxel volume. Java resolves these states directly into the read-only consumer. CompactObjectSource provides an optional default classification method; false emits nothing and requests the original visitor. Bo2LayerEditor material-name checks and EditObjectAttributes replacement-material choices use this capability. Other formats and random/custom objects keep their original visitBlocks implementation, every material draw and callback repetitions. The ordinary mutable visitor API is unchanged. Consumers must tolerate duplicates and must not edit voxel data during classification. Classification currently follows the existing objectSnapshots/Gen availability gate.

A first material-classification adapter created a full snapshot plane: four 48x32x24 objects measured 1.7517 / 1.4014 ms and 5,280 / 155,136 caller-allocated bytes (Java / candidate). It was replaced by the distinct-state route. The final measured operation builds the same sorted replacement-material set as the editor: Java/native medians 1.8279 / 0.2620 ms, median paired ratio 6.977x (3.643–10.990), allocations 5,280 / 5,824 bytes, matching classification hash -3863607678043502847. Ten warm-ups per mode and nine alternating pairs use release Rust; 76 native transactions are checked, one per object. The extra allocation is 136 bytes per object in this fixture. This is the complete material-classification stage, not complete dialog opening or file import.

Separate backend GenericObject(WPObject) snapshot measurements include all palette preparation, JNI work, packed result installation and metadata copying. Four transformed 48x32x24 legacy objects measured 7.7941 / 1.0435 ms, paired median 7.603x, allocations 13,859,776 / 160,640 bytes. Eight transformed 96x64x48 objects measured 135.3267 / 10.7628 ms, paired median 14.395x (8.989–23.599), allocations 221,774,528 / 2,385,664 bytes. Both use ten warm-ups and nine alternating pairs; all voxel masks/material identities are checked outside timing and native transaction counts are 76/152. These snapshot API results do not establish editor-wide or export speedups. Early runs that loaded the old test-JAR benchmark ahead of the newly compiled fixture are excluded; private run classpaths explicitly prepend core test-classes.

Separate JVMs retaining eight 96x64x48 snapshots after three GC cycles measured heap 27,177,552 / 13,325,432 bytes and direct buffers 8,192 / 8,192 bytes. Sampled peak RSS was 1,062,531,072 / 351,141,888 bytes, including startup, warm-up and validation, sampled every 100 ms. The observations apply to this retained snapshot library; they are not whole-editor memory measurements. GenericObjectBenchmark supports the legacy source and material-classification comparison; memory runs retain source/output references. Timing and retained-memory experiments are separate.

All 24 welt-objects tests pass in release. Seven direct release-DLL JNI cases cover complete snapshots, composed transformations, 300 legacy state palettes, source edits, dimension fallback, invalid/aliased transactions, NBT content after serialization, independent worker caches and preservation of custom random traversal. NBT compound keys are canonicalized for comparison while list order and values remain intact. The WPGUI reactor passes 18 core and four GUI tests without skips when welt.test.requireLegacySnapshots=true. The real object-attribute dialog asserts one classification transaction and exact replacement choices. Native tests remain conditional on portable builds without a suitable DLL; the require flag makes release validation mandatory. Generated DLL resources are updated locally and remain ignored by Git. Parallel backend edits remain unstaged.

### Modern schem material classification without a temporary volume

Schem now implements the optional CompactObjectSource classification capability. Its original integer indices and compact one/two-byte indices are read in one JNI transaction. Rust returns only distinct palette indices in original Z/X/Y first-encounter order, sharing the bounded per-worker bitset/vector scratch with legacy classification. Java resolves the unchanged Material references and preserves the existing mask rule excluding null palette entries and Material.AIR. Sparse slots, duplicate material aliases, custom block properties and live index changes preserve behavior. Invalid indices or unsupported representations emit no native callbacks and retain the original visitor. Existing snapshot/Gen flags and missing-symbol fallback remain in effect; no serialized field changes.

Four direct release-DLL cases with -Xcheck:jni cover versions 1/2/3, integer and native byte storage, two-byte indices above 255, sparse/aliased palettes, all-air data, live edits and invalid inputs without callback application. All 26 welt-objects release tests pass. The WPGUI reactor passes 22 core tests and four GUI tests without skips when requireIndexedClassification and requireLegacySnapshots are true. The actual attribute dialog now checks both legacy and modern sources, one classification transaction and exactly matching replacement choices.

The complete sorted material classification of four 48-cubed modern schems, ten warm-ups and nine alternating trials with release Rust, measured Java/native medians 8.4685 / 1.4460 ms, paired median 4.659x (2.198–28.666), caller allocations 1,408 / 1,504 bytes, matching hash 2581299865396929. All 76 native transactions are checked. The extra allocation is 24 bytes per object. The earlier baseline ran the original Java visitor in both modes; its 8.6464 / 10.7901 ms timings establish no native gain. This measurement covers classification used by the editor, not complete dialog opening, import or export.

Separate JVMs retaining the same integer-backed source and last classified material set measured post-GC heap 10,182,520 / 10,544,232 bytes, direct buffers 8,192 / 8,192 bytes and sampled peak RSS 99,684,352 / 102,838,272 bytes (Java/native). Source storage is held constant by disabling native schem loading. Peaks include startup, warm-up and validation, sampled every 100 ms. No memory reduction is claimed for classification. GenericObjectBenchmark supports standalone materials runs and reports zero reference-slot estimates for that operation; those estimates apply only to snapshot operations. The per-process timing observations are not alternating speed evidence.
### Bulk custom-material editor previews

`MixedMaterial.createPreview` is shared by the Swing custom-material dialog and
its headless verification harness. The deterministic BLOBS and LAYERED
classifiers run natively by default (`-Dwelt.native.materialPreview=false`
selects Java), which makes a 512 by 256 preview 1.35 to 2.3 times faster.
NOISE preserves its original Java random draws; SIMPLE, small previews, unusual
scales, oversized palettes and missing JNI symbols retain the Java renderer.

The WMP1 little-endian frame uses a 128-byte versioned header, eight bytes per
BLOBS row (scale and threshold), and row-major 32-bit palette indices. A complete
preview requires one JNI call. Frames, noise generators, prepared vertical axes
and column contexts are reused per worker. The frame lease remains active while
Java invokes colour callbacks, so nested previews cannot overwrite outer data.
No project serialization fields or material identifiers change.

Build the DLL in Rust release mode and run `MaterialPreviewParityTest` with
`-Dwelt.test.requireMaterialPreview=true`. The `welt-docking-tests` Maven profile
also runs `CustomMaterialPreviewIntegrationTest` against the actual Swing dialog
under its isolated application configuration. `MaterialPreviewBenchmark` measures
complete image creation with alternating execution order and supports separate
memory runs through `welt.benchmark.previewSolo` and `welt.benchmark.previewNative`.
### Bitmap brush intensity preparation

By default (`-Dwelt.native.bitmapBrush=false` disables it) the immutable bicubic
mask is reused across intensity changes, with one bulk JNI byte lookup per scaled mask when
`wp.native.gen` is enabled. Radius changes and reclaimed soft caches still
rebuild the mask through the original Java2D bicubic renderer. Clones share the
immutable mask and retain independent intensity planes. Ordinary strength reads
never call JNI. Unsupported sizes or missing native symbols use `RescaleOp`.

Build `welt-slices` in release mode and run `BitmapBrushParityTest` with
`-Dwelt.test.requireBitmapBrush=true`. This compares every byte input against
Java `RescaleOp`, every brush sample across sizes and intensities, clone state,
cache recreation and rejected aliased buffers. `BitmapBrushBenchmark` measures
intensity changes plus preparation of the first usable sample, alternates both
paths after warmup, and accepts `welt.benchmark.bitmapMode=java|native` for
separate memory measurements. This operation does not measure painting a world.
### Custom terrain colours in the fused viewport

`-Dwelt.native.viewport=true` now includes configured custom terrains with an
explicit display colour and SIMPLE materials with a constant surface colour.
The terrain palette is refreshed for each tile, including edits to the existing
`MixedMaterial` instance and replacement of a custom slot. This uses the existing
WVR frame and the same JNI transaction as layer composition and lighting.
Deterministic BLOBS and LAYERED mixtures without a colour override are included
in WVR version 5 (normal view) and version 6 (sampled view). Both versions append
compact WMF1 material selectors and unrounded surface heights to the existing
frame. Layers, materials and lighting run in the same JNI transaction per tile;
versions 1 through 4 remain supported. The normal view reuses its height cache,
while a sampled view copies only displayed surface heights under the tile lock.

WMF1 contains derived blob thresholds or run-length strata, preserving material
priority, world seeds, fractional heights, slope mutation order and relative
terrain anchors. Rust borrows model bytes only during JNI and reuses Perlin
state per worker. The frame is bounded at 4 MiB and the total Perlin generator
budget is 512 per worker transaction; inactive material workspaces are dropped.
Java clears temporary references to material models on success and fallback.
Malformed frames, unsupported model settings, NOISE mixtures, unconfigured
slots and extreme height metadata continue through Java. Random mixtures keep
the original random draw order. Model bounds and surface heights are validated
before any output pixel is written. No saved-world format changes are involved.

Run `CustomTerrainViewportParityTest` and `ViewportRenderParityTest` with
`-Dwelt.test.requireCustomViewport=true` after building the release DLL. The tests
compare complete images across light directions, zoom levels and layer anchors;
they also cover live palette changes, random draw order and fallback transitions.
`TileViewportBenchmark` accepts `-Dwelt.benchmark.viewportCustomTerrain=true` and
`compare-fused` to measure complete redraws and require every tile to use Rust.
For separate retained-memory runs, pass `-Dwelt.benchmark.viewportMemory=true`
with the `java` or `fused` operation. Select `-Dwelt.benchmark.viewportMixture=blobs|layered|fixed`
for the custom-terrain fixture and configure `welt.benchmark.viewportWarmups`
when checking JIT sensitivity. Keep paired and separate-process results distinct;
this optional path does not establish a general memory saving. Benchmark logs remain local.
### Slope graph compatibility

`SlopeHeightMap.clone()` preserves vertical scaling as well as its name, seed
and cloned child map. `SlopeHeightMapCloneTest` checks direct and composed clones.
Nested slope operators currently retain complete Java generation: JVM
`Math.tan` intrinsics can differ by one double-precision bit from `StrictMath.tan`
and the native tangent implementation. `CoordinateHeightMapGenerationParityTest`
checks that these graphs keep the Java path and preserve all stored tile planes
and random state. The `nested-slope` world-creation benchmark fixture is available
for Java profiling; native `compare` remains a strict acceptance gate and is not
expected to pass until this numerical compatibility issue is resolved.
### Compact temporary preview worlds

Palette storage is enabled by default for `MinecraftWorldObject`, including the
temporary worlds built by the layer preview creator. Set
`-Dwelt.compact.previewWorld=false` to restore the historical Java representation.
Dimensions which cannot fit a flat Java array also retain the historical storage.

The palette retains material identities and properties, with distinct AIR and
null entries. An unsigned byte plane promotes to a Java char plane as needed,
then to flat material references when the palette exceeds 65,536 entries.
`wp.native.gen=true` permits one whole-plane JNI transaction for byte-to-char
promotion when the release slices library is available; otherwise promotion
stays in Java. Ordinary per-block reads and writes never call JNI. Storage is
owned by the preview builder and published to readers after construction, as
with the previous mutable world. Clones own their mutable planes independently.
This change does not introduce persistence for preview objects: their historical
Box field currently prevents Java serialization.

Run `MinecraftWorldObjectStorageParityTest` after building the release library,
with `-Dwelt.test.requirePreviewWorld=true` to require the native promotion test.
It covers coordinate boundaries, nulls, material properties, reset, clones,
Java/native promotion and palette exhaustion. The real GUI-module benchmark is
`org.pepsoft.worldpainter.CompactLayerPreviewBenchmark`: set APPDATA to an isolated
local directory and pass that directory as `welt.benchmark.configRoot`. It warms
the JVM, alternates the storage representations, compares every material outside
timing and measures complete preview construction including post-processing.
`welt.benchmark.previewLayer` accepts `resources` (default), `frost`, `caverns`,
`chasms`, `groundcover` or `pockets`. The last two use custom materials.
For untimed parity smoke checks, use `welt.benchmark.previewWarmups=0` and
`welt.benchmark.previewSamples=1`; their timings are not performance evidence.
Resources offsets and the plant RNG are fixed only in the benchmark fixture.
Other generation kernels are disabled in this storage comparison.
For separate memory processes, set `welt.benchmark.previewSolo=true` and
`welt.benchmark.previewCompact=false` or `true`. Heap/direct-memory reporting is
included; process RSS must be sampled separately. The smaller core
`MinecraftWorldObjectStorageBenchmark` measures only construction/population and
must not be reported as a complete layer-preview or export benchmark.
### Bicubic operators in coordinate-aware generation

The opt-in coordinate graph route (`welt.native.coordinateGraphGeneration=true`,
with native procedural generation enabled) supports `BicubicHeightMap` around
supported graph children, including compositions with transforms and noise.
Integer entry coordinates keep Java's direct child delegation; floating entry
coordinates use its half-pixel shift, Catmull-Rom arithmetic order and corner
clamp. WTGP v3 opcode 14 stores a child index and seven integers at offsets
40..64: repeat/extent flags, cached width/height and the live extent rectangle.
Older native libraries reject the new opcode and retain complete Java fallback.
Unsupported children, including bitmap leaves handled by the separate bitmap
pipeline, also keep the existing route.

Interpolation reuses lattice samples inside Rust. Each bicubic node has a lazy,
collision-checked cache of at most 8192 entries owned by the native worker.
A tile epoch invalidates values between transactions, and changed program bytes
replace the previous program and caches. No JNI call is made per sample.
`BicubicHeightMap.copySamplingBounds` snapshots cached dimensions separately from
the live extent so later rectangle edits do not change the historical clipping
rules accidentally.

Run `CoordinateHeightMapGenerationParityTest` with
`-Dwelt.test.requireCoordinateGraph=true` and a release slices library. The tests
compare raw double heights and all tile planes, including negative and large
coordinates, integer/float domains, changed children/seeds, nested interpolation,
worker reuse and invalid transactions. Rust graph tests cover cache collisions,
fixed memory bounds, tile-epoch rollover and finite/repeating edge semantics.
`BitmapWorldCreationBenchmark` accepts
`-Dwelt.benchmark.creationSource=nested-bicubic` with the `compare` operation for
warmed alternating trials of source sampling, tile storage, themes and dimension
insertion. Use separate `java`/`rust` processes with
`welt.benchmark.creationMemory=true` for retained-memory reporting and sample
process RSS separately. This is a terrain-creation scenario, not an export or a
measurement of overall application speed.
### Compact tile undo history

Tile undo history now shares unchanged immutable 16x16 pages between historical
height, water and terrain grids. Byte/nibble layer maps copy only the layer first
edited in a new history frame. Current tile reads still use ordinary Java arrays;
there is no JNI call or decompression per cell. Cold history is reconstructed on
undo/redo or snapshot reads and cached weakly. Historical versions own their
pages independently, parent links are weak, and clearing/pruning/unregistering
releases versions. Existing project stream fields and serialVersionUIDs remain
unchanged; the compact wrappers are transient runtime undo state.

This deliberately trades some history transition CPU/allocation cost for lower
retained history memory. A live snapshot can retain reconstructed arrays in
addition to the pages. Set `-Dwelt.tileHistory.compact=false` at JVM startup to
restore the original undo representations; the setting is fixed at class load.
BIT layers and seeds keep their existing storage. No native duplicate, global
cache, background thread or modified external UndoManager dependency is added.

`TileHistoryStorageTest` exercises full-state model parity, page/layer sharing,
pruning, snapshot/save/load semantics and reference release. Run it along with
`TileUndoSnapshotTest`, `TileUniformTerrainMemoryTest`, `TileRenderDataSnapshotTest`,
`TileLayerBulkReadTest` and `SnapshotRandomParityTest`. The core test utility
`TileHistoryBenchmark` supports `short`, `tall`, `noise`, `focus` and `focus-tall`
profiles for complete strokes plus undo/redo, with checksum mode, retained heap,
allocation and RSS reporting. Compare independent reference/new JVMs with the
same warm-up and parameters; keep snapshots alive or release them explicitly
when interpreting retained-memory results. Reports stay local.
### Bitmap leaves in composed coordinate graphs

The coordinate graph route also accepts `BitmapHeightMap` leaves mixed with
noise, arithmetic, transforms, bicubic interpolation and supported displacement
controls. Existing standalone bitmap imports retain their specialised route.
This remains behind `welt.native.coordinateGraphGeneration=true` and native
procedural generation; unsupported inputs retain complete Java generation.

WTGP v4 separates stable 96-byte instructions from per-transaction bitmap
windows. Header words 36/40 contain the descriptor offset/count; words 44/48
contain the pixel offset/length. Each 32-byte descriptor contains logical X/Y,
width/height, sample kind, relative pixel offset, byte length and a zero reserved
word. Opcode 15 refers to a descriptor slot. Kinds are u8, u16, i16, u32, f32 and
f64, in that order, encoded little endian. Old native libraries reject v4 and
fall back; v3 graphs keep their unchanged format.

The Java planner follows coordinate domains conservatively and reads grouped
raster rows into compact windows. It snapshots current pixels on every tile,
including repeat/minimum-value edges and channel selection. A shared bitmap leaf
gets one union window. Only a reusable row is expanded to doubles. Windows are
limited to 262144 pixels and 4096 cells per side, with at most 3 MiB for the graph
packet; very large or unsupported domains keep Java. Custom rasters/buffers and
modified extent metadata also retain Java. Displacement bounds use image-format
metadata rather than scanning the entire image for its actual range.

Rust borrows typed pixels from the direct transaction for its duration. No image
copy or pointer survives JNI; only immutable instructions and bounded bicubic
lattice caches remain per worker. Compiler image references are cleared on both
success and fallback, so closing a project cannot leave the source image held by
that worker. Window/data changes invalidate lattice values for the next tile
without rebuilding unchanged expression instructions.

`GraphBitmapWindowsTest` checks the six sample precisions, wrapping, transforms,
live edits and domain limits. `BitmapGraphGenerationParityTest` checks raw doubles
and all tile planes, changed pixels/channels/seeds, multiple/shared sources,
deformation, invalid packets, clean compiler reuse, image-reference release and
Java fallback. Require it with `-Dwelt.test.requireBitmapGraph=true` after building
the release library. Run the existing coordinate, specialised bitmap and
procedural generation tests too. The creation benchmark accepts
`-Dwelt.benchmark.creationSource=image-noise`; compare the complete creation
operation and memory in separate JVMs. Additional packet/direct-buffer memory
and allocations must be included when interpreting its measured speed tradeoff.

### Lava-world creation in the grouped generation path

The existing bitmap, procedural and coordinate-graph generation switches also
support factories with `floodWithLava` under an exact `SimpleTheme`. Source
sampling, quantisation, terrain and theme layers retain one JNI transaction per
tile. Java applies its final lava mask with the existing whole-tile bit-layer
operation; there are no additional JNI calls or per-cell Java material writes.

The factory's original choice between batched fresh-theme initialization and
ordinary cell edits is shared by Java creation and native planning. This matters
for BIT_PER_CHUNK layers: ordinary edits preserve the last cell's value, while
fresh initialization accumulates true bits. WHIM versions 6 (bitmap) and 7
(procedural program) carry the ordinary-edit behavior. Existing versions remain
unchanged, and older native libraries reject the new versions before mutation
and retain Java fallback. The compact planes and native scratch are reused per
worker; saving formats and serialized identifiers are unchanged.

A SimpleTheme which itself configures FloodWithLava, custom
implementations and unsupported sources retain their original Java path. The
existing generation switches remain explicit; this addition enables no new
native path by default.

Run `LavaWorldGenerationParityTest` with `-Dwelt.test.requireLavaGeneration=true`
after building the release DLL. Tests compare every height, fluid, terrain and
layer cell, subsequent random state, theme-controlled lava and worker reuse
between lava and water worlds. `BitmapWorldCreationBenchmark` accepts
`-Dwelt.benchmark.creationLava=true` alongside its source and memory options;
its whole-world checksum then includes the lava mask. Use warmed alternating
`compare` trials for timing, separate `java`/`rust` JVMs for memory, and exclude
timings which overlap other builds or tests. Keep paired ratios distinct from
ratios of independent median times and do not infer an export speedup.

### Advanced climate themes on lava worlds

`-Dwelt.native.fancyGeneration=true` also supports lava-filled worlds with an
exact `FancyTheme`. Its existing WHIM5 transaction evaluates the source
neighbourhood, temperature, humidity, forest maps, terrain and climate layers
in one JNI call per tile. The theme neither reads nor edits FloodWithLava, so
Java applies the complete lava mask after the grouped planes using the existing
whole-tile setter. No new native kernel, wire version, persistent field or
serialized identifier is introduced.

The same source eligibility and callback guards remain in force. Custom maps,
overridden themes, mismatched factory/theme source identities, disabled fresh
theme batching and unsupported coordinates keep Java. Lava, water and live
climate changes share the worker safely; buffers remain owned by each worker.

Run `FancyLavaGenerationParityTest` with
`-Dwelt.test.requireFancyLavaGeneration=true` alongside the existing Fancy and
simple lava parity suites. Complete images of tile data include terrain,
heights, water, all climate layers and the lava mask. Tests also cover stock
continents, deformed sources, snow/climate boundaries, live settings, fallback,
random state and concurrent lava/water workers.

`FancyWorldCreationBenchmark` supports `welt.benchmark.creationLava=true`,
`welt.benchmark.fancySource=noise|stock` and separate-process
`welt.benchmark.creationMemory=true` in `java` or `rust` mode. The complete-world
checksum includes every present layer, including lava. Use `compare` for warmed
alternating whole-creation trials. Gains on lava creation must not be presented
as gains on Minecraft export or the complete application. Reports stay local.

### Compatible parallel project saving

WorldIO saves a single standard gzip member using bounded parallel deflate
blocks at the same default compression level as GZIPOutputStream. Each stream
owns its worker pool, buffers and Deflaters. At most twice the worker count of
512 KiB blocks is in flight; each block uses the previous 32 KiB dictionary.
The worker count is capped at eight and single-core machines use the original
compressor. Loading uses a 64 KiB gzip input buffer. World serialization, plugin
class loading and saved project versions remain unchanged.

Set `-Dwelt.worldio.parallelGzip=false` to retain the original single-threaded
compressor. Close releases buffers even while the closed stream remains
referenced; a compression worker finishing after interruption/close ends its
own Deflater exactly once. Failures close the underlying output stream.

Run ParallelGzipOutputStreamTest and WorldIoRoundTripTest both with the default
compressor and with the fallback property. They cover block boundaries, raw
standard-gzip validation, injected worker/output failures, interrupted closure,
old project fixtures, custom layers/materials, undo exclusion, serialized UIDs,
and complete logical round trips. WorldIoBenchmark profiles complete saving and
loading; use the same `-Dwio.fixtureFile=<synthetic-project>` for both modes and
check identical digestStart values. Separate generation of the fixture from the
measurements. Saving trades bounded compression workspace for parallelism; do
not describe smaller files as lower project memory usage. Reports stay local.

### Bounded heightmap image writing

Heightmap PNG/TIFF saves can opt into a reusable 128-row source with `-Dwelt.heightmap.streaming=true`. It preserves the existing sample formulas and holes; plain dimensions and tiles with supported ImageIO encoders are eligible. Custom providers, custom tiles and unsupported widths keep the dense path. The source cache has a fixed byte budget, and rasters returned to an encoder own their pixels. Unsigned 32-bit streamed TIFF uses the JDK encoder with an explicit unsigned sample tag. This flag remains disabled by default.

`HeightMapImageExportBenchmark` accepts `-Dwelt.benchmark.imageStreaming=true`: `compare` alternates the dense Java baseline and streamed native path, verifies every decoded sample, and checks both native and streamed coverage. Use release native libraries and warmups. `-Dwelt.benchmark.imageMemory=true` requires separate `java` and `rust` runs; its GC-instrumented times are not throughput measurements. Memory-pool peak sums are labelled separately from process resident memory. `HeightMapStreamingMemoryBenchmark dense|streamed` exercises a sparse large TIFF under a constrained heap and validates every pixel after writing; this cold capacity check is not a speed benchmark.

### Isometric viewport rasterisation

The 3D viewer rasterises natively by default (`-Dwelt.native.isometric=false` or `-Dwp.native.render=false` selects Java). WI3D version 1 sends compact columns, top-layer colours and the existing surface image in one direct frame per tile; Rust rasterises the complete image, including antialiasing, transparency, water, lava and frost. Java retains material selection and its lookup order. Tile data and neighbour edges are copied in groups into worker-owned buffers, and pixels return in one grouped transfer. The native path requires stock dimensions/tiles, the default colour scheme, supported image storage and bounded coordinates/heights; custom callbacks, unsupported layouts, random custom materials without fixed colours, unavailable symbols and refused frames retain Java.

`IsometricSceneBenchmark compare` warms both paths and alternates complete scene redraws, checking every image checksum and exact native tile coverage. Use a release DLL and a graphical Java environment. Run `java` and `rust` separately with `-Dwelt.benchmark.isometricMemory=true` to inspect memory; GC-instrumented timings are not throughput results. `IsometricRenderParityTest` compares every pixel in all directions and covers custom materials, layer visibility and live changes. `IsometricFrameValidationTest` checks JNI under `-Xcheck:jni` separately: enabling that checker for the Java2D reference also instruments its many native drawing calls and distorts drawing time. `-Dwelt.test.requireIsometric=true` requires the relevant native/screen support instead of silently skipping these tests.

### Grouped large height strokes

The grouped height path is used by default (`-Dwelt.native.largeHeightBrush=false` disables it) for supported unfiltered symmetric and bitmap brushes beyond the legacy footprint. WHTB version 7 uses the existing JNI transaction for height and SimpleTheme edits, retaining global X/Y order and the shared theme random state. Frames are limited to 1024 samples per side, 81 tiles and 16 MiB; older versions keep their previous bounds. The GUI supports radii up to 511. Unsupported filters, custom callbacks, custom tiles/themes, excessive packets and older native libraries retain the complete Java path. Buffers are reused by the editing worker; there is no JNI call per cell or Java replay of individual native edits.

`LargeHeightStrokeParityTest` checks the real GUI computation, all resulting height/water/terrain/layer planes, random draws, undo and fallback behaviour. `LargeHeightStrokeBenchmark <radius> java|rust|compare` measures complete stroke computation including brush sampling, theme, undo and notifications; it excludes the asynchronous display redraw. `compare` excludes warmups and alternates order, verifies all-plane checksums and theme random state, and requires one grouped transaction per themed stroke. Separate `java` and `rust` runs with `-Dwelt.benchmark.largeHeightMemory=true` inspect retained heap, memory-pool peak sums and direct memory; sample process RSS separately and do not use GC-instrumented timings as throughput results.

The same large-brush option covers stock unfiltered Flatten, Raise Only and Lower Only strokes through radius 511. Themed flattening reuses the ordered WHTB version 7 transaction; unthemed flattening uses the existing compact height-plane operation once per tile. Unsupported custom brush callbacks, custom tiles and filters retain Java before any grouped edit. There is no new JNI entry point. `LargeFlattenStrokeParityTest` verifies complete GUI ticks, all planes, random state, undo, coalesced notifications, bitmap brushes and refusals. Set `welt.test.requireLargeFlatten=true` to require the release library instead of skipping native coverage when it is absent.

`LargeFlattenStrokeBenchmark java|rust|compare` measures four complete flatten ticks with model notifications and history, excluding asynchronous display redraw. It excludes warmups and alternates paired order, validating the full result and theme random state outside the clock. `-Dwelt.benchmark.largeFlattenTheme=false` selects unthemed strokes; themed strokes are the default. Inspect memory in separate single-mode processes with `-Dwelt.benchmark.largeFlattenMemory=true`, sampling RSS independently. The native paths retain worker buffers; faster strokes do not imply lower retained memory.

### Bounded TIFF heightmap import

`-Dwelt.import.boundedTiff=true` enables an optional disk-backed snapshot for supported single-band TIFF heightmaps. The default remains the dense image path. Capture uses bounded decode bands and a shared bounded block cache; preview and import read the same immutable samples after capture. Replacing the image, cancelling or finishing the import releases the owned temporary file. Clones borrow the owner's storage. Image capture and dense decoding run outside the event thread by default; see asynchronous image loading below.

Only the verified TwelveMonkeys TIFF reader and supported strip/tile layouts use the bounded path. Unknown readers, unsupported image types and compressed strips or tiles taller than a capture band retain dense loading. Disk storage and the operating system's file cache are additional costs; bounded image storage does not bound the memory of the imported world. Unsigned integer heights, floating range traversal order and reader-specific floating sample conversion match the existing scalar image semantics.

Run `CachedImageHeightMapTest`, `BoundedTiffImportParityTest` and `ImportHeightMapDialogIntegrationTest` for sample, import, preview and dialog ownership coverage. The graphical dialog test requires `welt-docking-tests`. `BoundedTiffImportSpeed` measures opening, range analysis, preview, retained-world import and close with excluded warmups and alternating order; `BoundedTiffImportBenchmark` provides separate instrumented memory/capacity checks. A large image sweep is not a retained-world import benchmark.

The shared decoded cache stores 128x128 blocks, with a bounded useful-sample budget of 16 MiB. Each decoded double array remains below G1's humongous-object threshold even with the smallest region size. Metadata, decode bands, temporary disk storage and operating-system file caching are additional costs; the budget is not a bound on the process or the imported world.

### Grouped large smoothing strokes

The optional `welt.native.largeHeightBrush` setting also covers stock unfiltered Smooth brushes through radius 506, including the five-cell neighbour border. Themed smoothing uses WHTB version 8; unthemed smoothing uses WLSM version 2. Both reuse existing JNI entry points, preserve an immutable input neighbourhood and apply results in grouped tile updates. Older layouts retain their original limits. Unsupported callbacks, custom neighbour tiles, filters, oversized frames or unavailable native versions retain Java before any grouped edits. Small unthemed smoothing retains its separate `wp.native.gen.smoothCompact` setting.

Large smoothing accumulates samples in their original X/Y order using eleven reusable columns of sums and counts. Each input value is sampled once; successive output columns reuse the workspace without changing floating addition order. `LargeSmoothStrokeParityTest` checks complete GUI computation, all planes, theme random state, undo, notifications, maximum bitmap footprints and refusal of custom tiles in the halo. `welt.test.requireLargeSmooth=true` requires native coverage rather than skipping an unsupported environment.

`LargeSmoothStrokeBenchmark java|rust|compare` measures two complete ticks with strengths, neighbourhood processing, optional theme, history and model notifications, excluding asynchronous display redraw. It uses excluded warmups, alternating paired order and full-result validation outside the clock. `welt.benchmark.largeSmoothTheme=false` selects unthemed strokes. Inspect memory in separate single-mode runs with `welt.benchmark.largeSmoothMemory=true` and process RSS sampling; GC-instrumented timings are not speed measurements.

### Grouped large mountain strokes

The same setting also covers supported stock symmetric, cached bitmap and rotated mountain brushes through effective radius 511, in either direction. Themed strokes use WHTB version 9 with the existing ordered transaction, preserving peak sampling, normalisation, the original Perlin expression and random layer draws. Unthemed strokes use the existing compact mountain operation once per tile. Older frame versions and small-stroke options retain their previous limits. Custom callbacks, filters, unknown tiles/themes, excessive frame payloads and unavailable native versions retain the full Java traversal before grouped edits. The shared 16 MiB frame budget may require fallback for large footprints with many layer planes.

`LargeMountainStrokeParityTest` covers complete ticks with rich theme layers, nontrivial random draws, undo, notifications, holes, negative coordinates, rotated stock brushes, maximum bitmap footprints and short/tall height planes. `welt.test.requireLargeMountain=true` requires native coverage instead of skipping a missing library. `LargeMountainStrokeBenchmark java|rust|compare` measures four complete ticks, including brush sampling, noise, theme, history and model notifications; fixture construction and asynchronous display redraw are excluded. It excludes warmups and alternates paired order, checking full-plane digests, random state and exact native coverage. Set `welt.benchmark.largeMountainTheme=false` for unthemed strokes. Inspect memory in separate single-mode runs with `welt.benchmark.largeMountainMemory=true`, sampling process RSS independently; do not use GC-instrumented times as speed measurements.

### Bounded TIFF mask import

`-Dwelt.import.boundedMaskTiff=true` opts mask imports into the same bounded TIFF snapshot as heightmaps, independently of `welt.import.boundedTiff`. The default remains dense loading. The importer preserves its public BufferedImage constructor; supported grey sources use existing grouped Rust mask transactions without reconstructing a full raster. Scaling, mapping, clearing, ordered random draws and model updates keep their existing semantics. The dialog owns and closes the capture on image replacement, cancellation, import completion or failure, and window closure.

Colour, indexed, signed integer and unsupported reader/layout cases retain dense loading. Floating masks whose range cannot be derived exactly from the snapshot's canonical range also retain dense loading. Mask range rules intentionally preserve the historical scalar importer, including its unsigned integer and initial-bound conventions. Image capture and dense decoding run outside the event thread by default; see asynchronous image loading below. Disk-backed capture can save source memory on large images while taking longer to open; it does not bound retained-world memory or guarantee less memory for small images.

Run `BoundedMaskImportParityTest`, `MaskImportParityTest` and `ImageRangeParityTest` for mappings, planes, progress, range and native coverage. `ImportMaskDialogIntegrationTest` exercises the actual dialog under `welt-docking-tests`. `BoundedMaskImportSpeed` measures complete opening, analysis, retained-world import and close with excluded warmups and alternating order. `BoundedMaskImportBenchmark` supplies separate memory/capacity observations; source-only checks must not be reported as complete imports.

### Asynchronous image loading

Heightmap and mask dialogs decode and analyse images outside the Swing event thread by default. Each dialog keeps only its latest request; obsolete results are released without replacing the current selection. Closing or cancelling releases owned snapshots and image references. An invalid heightmap path clears the previous selection and disables import. The shared loader permits two active decoders and eight waiting dialogs; saturation asks the user to select the file again. A decoder which ignores ImageIO cancellation may finish its current read, but its obsolete result is discarded. `-Dwelt.import.asyncImages=false` selects the diagnostic synchronous path with the same selection and ownership rules.

`BackgroundImageLoaderTest`, `BoundedTiffCaptureCancellationTest`, `ImportHeightMapDialogIntegrationTest` and `ImportMaskDialogIntegrationTest` verify cancellation, bounded scheduling, late results and actual dialog imports. GUI tests require `welt-docking-tests`. `ImageLoadResponsiveness` measures complete dialog opening and event-thread latency separately; moving decoding off the event thread does not imply faster decoding.

### Shared uniform water planes

Stock tall tiles share immutable uniform water planes by default, with copy-on-write for edits and undo. The weak cache has a fixed key budget and retains no nonzero plane strongly. Custom tile subclasses preserve their previous protected-buffer behaviour. Serialized tiles retain independent arrays for compatibility with older readers. `-Dwelt.tile.shareTallWater=false` disables new nonzero sharing for diagnostics; existing shared planes remain protected from mutation.

`TallWaterStorageTest`, `TileHistoryStorageTest`, `UniformEditParityTest` and `WorldIoRoundTripTest` cover editing, undo, transforms, unsigned levels and save/load compatibility. `LiveTileStorageBenchmark compare` alternates full dimension creation with sharing disabled/enabled using the same generator, including a water edit and undo. Standalone `java` and `rust` modes with `-Dwelt.benchmark.liveTileMemory=true` inspect retained memory separately. Check the benchmark's accepted properties before running it; GC-instrumented timings are not throughput measurements. The retained-plane saving is specific to uniform water and is not a general application memory guarantee.

### Grouped large Sponge strokes

Large stock Sponge strokes through effective radius511 are processed natively by default (`-Dwelt.native.largeFluidBrush=false` disables it). The editor samples a tile-sized reusable strength buffer, runs the existing WLFB transaction once per touched tile and applies water/lava changes through the existing copy-on-write and history mechanisms. There is no full-footprint strength array, new JNI entry point or change to the saved world format. Drying preserves lava flags; resetting restores the configured water level and clears lava exactly as the Java tool does. Filters, custom callbacks, custom tiles/dimensions and unsupported coordinates retain Java before sampling or editing.

`LargeSpongeStrokeParityTest` compares complete GUI ticks, all planes, notifications, undo/redo, rotated and bitmap footprints, short/tall storage and refusals. `welt.test.requireLargeSponge=true` requires native support rather than skipping it. `FluidBrushParityTest` covers the existing tile transaction. `LargeSpongeStrokeBenchmark java|rust|compare` measures four complete alternating dry/reset ticks, including brush sampling, history and notifications, excluding asynchronous redraw and fixture creation. Warmups are excluded, paired order alternates and complete digests plus exact tile transaction counts are checked outside timing. Use separate `java` and `rust` processes with `welt.benchmark.largeSpongeMemory=true` for retained heap/direct memory; sample process RSS separately. Faster strokes do not imply less retained memory or a faster Minecraft export.

### Grouped large intensity and combined-layer strokes

Large unfiltered intensity painting and supported non-dithered combined-layer strokes are processed natively by default (`-Dwelt.native.largeLayerBrush=false` disables it). Cached symmetric/rotated brushes and stock bitmap brushes with footprints up to1024 samples per side use the existing WLBP tile transactions. One transaction updates intensity and optional terrain/biome together; Java retains at most one tile of sampled strengths and an optional threshold mask per worker. No full-footprint input arrays or new JNI symbols are introduced. Small strokes retain their existing paths.

Removal retains Java's rounding/truncation choice for the whole brush footprint. Removing a combined layer with a terrain which must be restored through the theme retains Java. Deferred terrain/biome application at export remains deferred. Filters, custom callbacks, custom tile/dimension implementations and unsupported metadata retain Java before the grouped operation edits anything. All edits use the existing notification, copy-on-write and history mechanisms.

`LargeLayerStrokeParityTest` checks all planes, random state, notifications, undo/redo, repeated moving strokes, biome removal, deferred export, rotated/bitmap footprints and refusals. `NibbleLayerPaintParityTest` and `CombinedLayerPaintParityTest` cover the existing paths. Set `welt.test.requireLargeLayer=true` to require native coverage. `LargeLayerStrokeBenchmark java|rust|compare` measures four complete combined-layer strokes with history and notifications, excluding fixture creation and asynchronous redraw. Comparison excludes warmups, alternates paired order and checks full digests plus exact native tile counts outside timing. Separate `java` and `rust` runs with `welt.benchmark.largeLayerMemory=true` inspect retained heap/direct memory; observe process RSS separately. GC-instrumented times are not throughput measurements.

### Grouped large River Paint strokes

Supported River Paint strokes with effective radii256 through511 are processed natively by default (`-Dwelt.native.largeRiver=false` disables it). WLRP's existing JNI entry point accepts versioned WLRV v2 compact planes: heights, water levels, a strength/slope value and cell classes. One call finds the edge water level and changes the same buffer; grouped tile application preserves the existing conversions, copy-on-write, history and notifications. Brush strengths and the original double-precision slope expression remain in Java, written directly into the native buffer. Older WLRV v1 calls retain their bounds and format.

Stock cached symmetric/rotated and exact bitmap brushes without filters are eligible. Custom tiles/dimensions, custom callbacks, unsupported footprints and overflowing origins refuse before brush sampling. A native frame refusal leaves the model and drag state unchanged and retains Java; preparing a frame may already have sampled the eligible pure brush. The water level cannot rise during a drag. A reusable direct buffer remains attached to the painting worker, bounded to approximately13.6MB at the largest footprint, in addition to any previously used v1 workspace; faster edits do not imply less retained memory.

`LargeRiverStrokeParityTest` verifies full drags, every plane, falling levels and attempted rises, water/lava, bitmap/rotated footprints, shared water, undo/redo and atomic refusals including extreme long origins. `RiverAccessParityTest` covers the previous path. Set `welt.test.requireLargeRiver=true` to require native coverage. `LargeRiverStrokeBenchmark compare` measures complete moving strokes including forces, copies, JNI, edits, history and notifications, excluding asynchronous redraw and setup, with excluded warmups and alternating paired order. Separate single-mode JVMs with `welt.benchmark.largeRiverMemory=true` inspect heap/direct memory; memory-pool peak sums are not RSS. Test rotated Java2D brush parity without `-Xcheck:jni` on environments where that checker changes Java2D's raster; run the other JNI checks separately.

### Shared scratch storage for editor transactions

The grouped themed height tools (including Mountain, Flatten and Smooth) and both River Paint frame versions borrow direct storage from the same worker-local pool. Switching between these tools retains only the largest idle buffer, rather than a separate large buffer for each tool. Existing feature flags and Java fallbacks remain in effect; no additional setting is required.

Each synchronous transaction owns an exclusive lease through preparation, native processing and grouped application. Nested callbacks receive independent storage, and exceptional exits return their lease. Buffers and their views must not escape the transaction or be retained by asynchronous native code. The idle buffer is bounded by the existing themed frame limit; nested active transactions and JVM collection of superseded buffers can temporarily require more memory. This does not bound world data, undo history, process RSS or buffers of other tools.

`EditorBufferPoolTest` covers reuse, nesting, worker isolation and exceptional release. `EditorBufferTransactionParityTest` compares nested River edits and failed brush callbacks with the scalar result. `MixedBrushMemoryBenchmark` exercises alternating complete Mountain and River edits with history preparation, all-plane digests and theme random state; setup and asynchronous redraw are excluded. Compare previous/current builds in alternating separate JVMs after warmup. Use `-Dwelt.benchmark.mixedMemory=true` for separate retained heap/direct measurements; GC-instrumented times are not throughput measurements.

### Grouped large terrain strokes

Grouped unfiltered, non-dithered terrain painting is used by default (`-Dwelt.native.largeTerrainBrush=false` disables it) for cached brushes larger than the previous small-footprint limit, through 1024 samples per side. Symmetric brushes, stock bitmap brushes and stock rotated brushes reuse one tile mask per worker and the existing WLBM native transaction per selected tile. No full-footprint mask or new native ABI is introduced. Custom terrain values use the existing terrain palette indices.

Removal, filters, dithering, custom brush callbacks, custom tiles/dimensions and unsupported bounds retain the existing paths. Edits use normal tile copy-on-write, undo and notifications. `LargeTerrainStrokeParityTest` covers all planes, missing tiles, negative coordinates, rotated/bitmap brushes, moving strokes, undo/redo, notifications and refusals. Set `welt.test.requireLargeTerrain=true` to require native support. `LargeTerrainStrokeBenchmark compare` measures complete strokes with history and notifications, excluded warmups and alternating order; setup and asynchronous redraw are excluded. Separate single-mode runs with `welt.benchmark.largeTerrainMemory=true` inspect retained heap/direct memory. This small editor operation is not a benchmark of complete world export or overall application speed.

### Water storage after world rescaling

Completed rescaled tall tiles reuse shared uniform water planes on both the Java and native paths. Non-uniform water retains its exact samples and private storage. The existing `welt.tile.shareTallWater=false` setting disables sharing; tile edits and undo retain copy-on-write isolation, and serialized tiles keep their existing representation.

`ScalingWaterStorageTest` checks complete planes, serialized bytes, unchanged sources, non-uniform lakes and edits with undo/redo after a real dimension transform. `ScalingWorldBenchmark` measures whole-world transforms and scaling with a fixed worker count and breaks down retained source, destination and border storage after collection. These retained-memory estimates are separate from allocation volume and process peak RSS.

### Native storage for idle tiles

Stock tiles that have not been accessed for a while keep their heights, water levels, terrain and byte layers in compact native storage instead of Java arrays. A background thread parks tiles of open dimensions after 15 idle seconds, every tile idle for two seconds while the Java heap is more than 70% full, and freshly loaded tiles at its next pass. Any access restores a tile transparently through the existing buffer access points; a tile that was only read since then is parked again without re-encoding after two idle seconds. Planes are encoded losslessly as a single value, a palette, or median-predicted residuals with varint or Golomb-Rice coding, whichever is smallest. Decoding reconstructs each cell from a branch-free form of the median predictor and reads a Golomb-Rice code in one step whenever its bits are already loaded; a parked height plane decodes in about 85 µs, which makes restoring tiles and rendering parked tiles zoomed out roughly a third faster than with the original decoder.

Undo, redo, snapshots and saving behave as before: planes held by the undo history are parked inside their history versions, layer maps keep their instance and iteration order, and saved tiles are byte-identical. Shared uniform planes, custom tile subclasses, tiles with inhibited events and bit layers stay in Java. Without the native library everything stays in Java.

The undo history uses the same store. A grid or layer version without a predecessor, or one in which much of the plane changed, becomes a compact base plane when that is smaller than its pages; later versions store only the pages that differ, on top of the shared base.

Parking alone does not shrink the process: the replaced arrays stay on the heap until the next collection, and an idle editor allocates too little to trigger one, so the JVM would keep the memory of a freshly loaded world indefinitely. Once a burst of parking has moved at least 512 planes, the background thread therefore requests a collection, at most once a minute. By then the heap holds little more than the live data, so the pause is short (about 25 ms on a slow laptop CPU). With a 1600-tile world of 384 blocks high, the committed heap drops from 390-480 MiB to about 74 MiB within four seconds of loading, plus 29 MiB of native storage. The checks `Dimension` runs on its tiles while it is being loaded no longer count as accesses, so loaded tiles are parked by the first pass rather than after the idle delay.

Rendering zoomed out views reads parked tiles without bringing them back: the terrain, heights, water levels and byte layers it samples are decoded straight from native storage into a few reusable buffers of the rendering thread, with or without an undo history, and the tile stays parked. Browsing a freshly loaded world therefore no longer brings every visible tile back into the Java heap: with 1600 generated tiles of 384 blocks high and painted biomes, parked in 18 MiB of heap, sampling every tile for a zoomed out view leaves the heap at 18 MiB and takes 250 to 500 ms, where bringing the tiles back took about 600 ms and 166 MiB. Tiles that are already in Java still count the render as an access, so tiles being worked on stay there. The bulk reads behind the grouped editor transactions (height, smoothing, erosion, river, flood and selection frames) and the per-chunk layer reads of the native Resources exporter read parked tiles in the same way, so the tiles around a stroke that are only read, such as the neighbours a smoothing brush samples, stay parked; only the tiles a transaction changes are brought back. The same goes for the questions asked of every tile of a dimension: its lowest and highest height, the terrains and highest water level it uses, and whether it holds a layer. Those used to bring every tile of the world back into Java at once, for instance when checking a loaded world for missing custom terrains or deciding which tiles a layer exporter visits.

Per block bit layers (frost, rivers, tunnel layers, read only and the like) are parked with the rest of a tile that has no undo manager, one cell per block in the native plane store, where runs of set or clear blocks take next to nothing; bit per chunk layers hold 64 bits and stay in Java. They come back on their own, without the rest of the tile, when a bit is read or written, and as long as they are only read their parked copy is kept and they are parked again for free. Listing the layers of a tile and drawing a bit layer read them in place, so rendering leaves them parked, and they are restored with the capacity they had, so a saved tile is written byte for byte as before. With two such layers, 1600 parked tiles hold 19 MiB of heap instead of 26 MiB. Tiles with an undo manager, which every dimension shown in the editor has, park the bit layers of their current history version in the same way, and every older version of them is kept in the native plane store from the moment it becomes history. A history version hands out a new map each time it is decoded and never changes it in place, so snapshots taken for exports and the 3D view go on reading the values they started with. With two such layers and three steps of history, 1600 parked tiles hold 24 MiB of heap instead of 47 MiB.

Exports still bring tiles back as they read them, cell by cell. That costs little: exporting 400 parked tiles of 384 blocks high brought about 37 MiB back into the heap, against a peak of 975 MiB taken by the chunks being exported, and tiles that were only read are parked again shortly afterwards.

Reading the cells of parked tiles in place during an export, as rendering does, was tried and measured about 15% slower on a 64-tile export: every cell read then goes through the per-thread plane cache, where a restored tile is a plain array read. Exports therefore keep restoring the tiles they read. A world without an undo history is exported with a temporary one, so that the changes made for the export can be rolled back, and the tiles used to be handed back as plain arrays when it was removed, keeping every tile in Java after the export. A tile whose planes were parked in the history is now parked again as it leaves an undo manager; the export output is unchanged and its duration is the same within measurement noise.

System properties: `welt.tileStorage.native=false` disables native storage, `welt.tileStorage.idleSeconds` sets the idle delay (15 by default, at least 2), `welt.tileStorage.parkOnLoad=false` treats freshly loaded tiles as just accessed and `welt.tileStorage.releaseHeap=false` never requests a collection.

`TileStorageTest` covers exact round trips, restore on access, undo and redo with parked planes, registration of parked tiles, saving, vertical resizing, concurrent readers and compaction of tracked dimensions; `TileHistoryStorageTest` covers base planes in the history. `TileStorageBenchmark` reports retained heap and native bytes before and after parking a large world, and can save and reload it (`save`/`load` with a file name) to compare loading into a small heap. `GlobalEditHistoryBenchmark` measures the history retained after edits that change every tile (`heights` or `biomes`). Java serialization keeps every shared object it reads until the stream is closed, so loading a world used to need the complete Java arrays of all its tiles at once. The planes of a tile are now serialized as unshared fields, which changes nothing in the saved bytes (no two tiles ever share a plane in a saved world, in this fork or upstream) but lets the stream forget them, and a tile read while more than 70% of the heap is in use is parked straight away. A world of 1600 tall tiles that needed more than 192 MiB of heap to load now loads in 96 MiB; with enough heap, loading is as fast as before. Saving had the same problem the other way round: an ObjectOutputStream keeps every shared object it writes, so saving parked tiles, each of which is decoded to be written and parked again, kept the planes of the whole world. The same 1600 parked tiles failed to save in 192 MiB and now save in 64 MiB, to identical bytes. A dimension also used to bring all its tiles up to date before writing any of them, which restored the whole world on every save and left it in Java afterwards; each tile now does so as it is written and is parked again straight away. Saving a world of 1600 parked tall tiles through `WorldIO`, which failed in 128 MiB of heap, now succeeds in 64 MiB, leaves every tile parked, and writes the same tile data. Operations on a whole dimension, which go through its tile visitor, change the tiles faster than they become idle; while more than 70% of the heap is in use, the visitor parks each tile as soon as it is done with it. Raising every tile of the same world, which failed in 128 MiB, now succeeds in 64 MiB, and takes as long as before when the heap is large enough. The byte layers, which are values of a map, are still kept until the end of loading.

#### What still brings a parked tile back

Everything that only reads a tile in bulk works on the parked planes where they are: rendering, the grouped editor and export transactions, the statistics and layer queries asked of every tile of a dimension, and the layer order needed to copy a selection. A tile is still brought back into Java by the operations that change it, which need the arrays they write to, and by the getters that read one cell at a time, such as `getHeight(x, y)`. Those are called many times in a row for the same tile, by the export among others; reading parked planes in place for each call was measured to make an export about 15% slower than bringing the tile back once, and a tile that was only read is parked again without re-encoding once it is idle.

The native code never calls back into Java, and every native call works on a whole tile, chunk, batch of columns or stroke, never on a single cell.

### Compact chunk sections during export

A chunk section keeps its 4096 block states as one byte each, indexing a palette of the exact `Material` instances stored, for as long as it holds at most 256 distinct instances; beyond that it switches to one reference per block for good. Reads return the same instances as before and packing produces the same palette and data, so exported chunks are unchanged. A filled 1.18 chunk retains 39 KiB instead of 149 KiB, and a complete single-threaded 1.18 export of the generated test world peaks at 134 MiB of heap instead of 229 MiB and runs about 1.1 times faster, with identical NBT. `-Dwelt.packedArrayCube.compactValues=false` restores one reference per block. Cubes of at most 256 values, such as biome cubes, always use references. The smallest heap in which a single-threaded export of a simple four region world completes drops from 228-256 MB to 112-128 MB, so the memory the export thread count allows for per region is now 150 MB instead of 250 MB, keeping a margin for objects and entities, which did not shrink. Building a palette also reuses the index of the previous value for runs of the same instance, which makes packing a typical section five to seven times faster. A compact section is packed straight from its byte indexes: its palette can only shrink when packed, so the width of the packed indexes is nearly always known before the palette is collected, and both happen in one pass, with no intermediate arrays and no bit set. That brings packing a typical underground section from about 14 to about 4 microseconds, which shortens the disk writing phase of a single-threaded export of the generated test world by roughly a tenth, with identical chunks. In the rare case where the palette does shrink enough to need fewer bits, the indexes are packed again.

`PackedArrayCubeCompactValuesTest` checks that every access path returns the stored instances through palette growth, the switch to references, fills and a pack and unpack round trip; `PackedArrayCubePackingTest` checks packing against a per-value reference for every index width and layout, from the compact form, from references and from palette index storage. `ExportFullWorldCampaignTest` compares complete exports with and without the compact form when run with `-Dwelt.export.campaign=true -Dwelt.export.modernChunkCampaign=true -Dwelt.export.compactPaletteStorageCampaign=true -Dwelt.export.storageProperty=welt.packedArrayCube.compactValues`.

### Tile lookups

`Dimension.getTile(int, int)` took the dimension's read lock and hashed a `Point` for every call, and exporters and editors call it, through `getIntHeightAt` and similar methods, for nearly every block or cell. Each thread now remembers the tile it last looked up, weakly so that it never keeps a closed world in memory, until a tile is added or removed. A height lookup over 16 tiles drops from 44 to 19 ns on one thread and from 197 to 8 ns of wall time with four threads, which no longer contend for the lock. `DimensionTileLookupTest` checks that added and removed tiles are seen at once, on the same and on other threads.

### Native first light pass for 1.18+ chunks

The first pass of the export light calculation runs in Rust for chunks in the 1.18+ format (`welt_export::light_pass`, `SectionLightPass`), on by default; `-Dwelt.native.lightPass=false` selects Java. One JNI call per chunk receives each section as nothing, a single material or its one-byte compact indexes with a table of material codes, together with the light arrays that exist. The pass keeps the Java block order and its side effects: a light write creates the section and its array only when the value differs from the default, and a new sky light array above the highest one so far changes the default of the sections below it. Rust reports which sections and arrays it created, and Java creates exactly those, so the chunk ends up identical. Within one layer the order of the blocks makes no difference, so Rust scans layers in storage order. Explicit leaf distances are cleared beforehand through the chunk with the same calls in the same order. Sections it cannot describe, such as those with more than 256 distinct materials, leave the chunk to the Java pass.

`SectionLightPassTest` compares the native and Java passes on random chunks for every combination of sky light, block light and leaf distances, including existing light arrays, uniform sections and leaves with explicit distances; the Rust tests compare the kernel with a literal model of the chunk's setters. A complete single-threaded 1.18 export of the generated test world, alternating both passes in one JVM, runs 1.03 times faster with identical chunks apart from the randomly delayed scheduled ticks. `ExportFullWorldCampaignTest` accepts `-Dwelt.export.platform=JAVA_ANVIL_1_18` for modern chunk campaigns and `-Dwelt.export.ignoreScheduledTicks=true` to compare such platforms.

### Light and dark themes

The user interface uses FlatLaf, with a light and a dark theme sharing a restrained, flat style and a blue accent colour. By default it follows the operating system (the app mode of the Windows personalisation settings, the macOS appearance, or the GNOME colour scheme); the visual theme in the preferences can also be set to light or dark, effective after a restart. The former Metal and Nimbus settings now stand for the light theme and the dark ones for the dark theme. `-Dwelt.theme=system|light|dark` overrides the preference, for instance to check both themes. Safe mode still installs no theme.

### Creating the chunks of a region on several threads

Regions are exported in parallel, so a world of fewer regions than threads used to leave threads idle: a world of a single region was exported on one thread. The threads left over are now shared between the regions being exported (within the configured maximum thread count), and each region creates the chunks of its first pass, which depend only on their own coordinates, on that many threads, each with its own chunk factory and layer exporters as each region has. The chunks are added to the region and their statistics collected in the usual order. The same threads serialise and compress the chunks of the region when it is saved, after which the chunks are written to the region files one after the other in the usual order, so the files come out byte for byte the same. A world of one region exports about twice as fast on four threads (9 s down to 4.3 s on the test fixture).

The output does not depend on the number of threads. The random properties of plants (the age of kelp, the facing of pumpkins and so on) used to come from one shared, unseeded generator, as did how far the stone mix terrain reaches below zero, so they depended on the order in which chunks were created and changed from one export to the next. Each thread now has its own plant generator, seeded from the position by the chunk factory and the plant layer exporter, and the stone mix depth is drawn from the position. The same goes for the materials of custom terrains mixed at random, which are now drawn from a hash of the position (white noise as before, and no longer contended for by the export threads), and for the random variants of the blocks of BO3 objects, seeded from the position of each object placed. Exports of the generated test world are byte for byte identical from one run to the next and on one or eight threads. The noise generators of the terrains and custom materials are shared by all threads and seeded when first needed; they are now seeded through a guard that only lets a thread use them once every generator of the group is seeded, which used to let the first flowers of an export come out differently now and then when several threads started at once.

### Native sweep of the second light pass

The second pass of the export light calculation starts with a complete sweep of the dirty area, chunk by chunk, in which every block is recalculated from its six neighbours and every change is visible to the blocks visited after it. That sweep now runs in Rust for chunks in the 1.18+ format (`welt_export::light_sweep`, `SectionLightSweep`), on by default; `-Dwelt.native.lightSweep=false` selects Java. During its part of the sweep a chunk only changes its own blocks and only reads the blocks along the faces of its four neighbours, which do not change meanwhile, so one JNI call per chunk receives the chunk's sections as for the first pass, together with the sky light, block light and leaf distance of those faces. Rust keeps the Java block order and setter semantics, and reports the changed blocks, the new leaf distances and the sections and arrays it created; Java applies the leaf distances in the original order, so that section palettes grow in the same order. The later passes, which only visit the blocks next to changed ones, remain in Java. `SectionLightSweepTest` compares the complete light calculation of random groups of chunks, and full exports of the generated test world are byte for byte identical.

Post processing classifies the blocks of chunks in the 1.18+ format by section palette, marking the blocks a rule may apply to, the blocks a rule may look at below them and the water and lava that may flow. The marks are kept column by column, so the rules jump from one marked block of a column to the next a word at a time instead of testing every height, deciding exactly as before which blocks to look at. For the generated test world this takes post processing from about 0.35 to about 0.25 seconds, with identical chunks; `Java1_15PostProcessorTest` compares chunks handled this way with columns examined block by block on random terrain.

The sub surface of a column is written a run of identical materials at a time: chunks set such a run section by section with a single palette lookup, as setting each block would, which halves the time spent filling the sub surface of the generated test world (about a tenth of its terrain generation), with identical chunks (`ColumnFillTest`).

The final step of the light calculation now passes over sections whose palette holds no material it could change (floating leaves when they are removed, and blocks that receive light without transmitting it). On the generated test world the light calculation of a 1.18 export drops from about 0.9 s to 0.6 s.

The sweep leaves the block light of a section alone when no block light can reach it: when there is none in the section, in the sections just above (as the sweep has left them) and below, or along the faces next to it. A block only takes the brightest light of its neighbours less its opacity, and an opaque light source keeps the light it has, so nothing in such a section could change. Underground lava pockets aside, most sections are dark, and the native sweep of the generated test world takes about 30% less time. Sky light is left alone in the same way in sections that no daylight can reach, counting a section without sky light above the highest lit one, and the space above the world, as lit; on the generated test world more than half of the swept sections skip each kind of light.

The light, and the leaf distance, along the four faces a chunk shares with its neighbours are assembled in a plain array per face and copied into the frame at once, instead of three checked writes into the direct buffer per block; that takes about a third off the time Java spends preparing the sweep of the generated test world, with identical chunks.

### Native sub surface columns

The default theme fills the ground under its slopes and surface layers with the Stone Mix terrain, which takes granite, diorite or andesite wherever the noise of that material, tried in that order, exceeds its chance, and stone elsewhere, fading to tuff and deepslate just below zero. Java evaluated up to three 3D Perlin noises for every block of every column, which made the sub surface by far the largest part of exporting a large world. The materials of a whole column are now decided in Rust (`welt_gen::stone_mix`, `Terrain.stoneMixColumn`) with the column scan of the native Resources exporter: lattice cells whose noise cannot exceed a chance are passed over without sampling, and the blocks a material takes are not sampled again for the next one. Java writes the column a run of identical materials at a time, as before. On by default; `-Dwelt.native.stoneMix=false` selects Java. On a world of 1600 tiles of 384 blocks high exported on four threads, terrain generation went from about 292 to 104 seconds of processor time and the whole export from 190 to 143 seconds, with all 102,400 chunks identical (`SubsurfaceColumnParityTest` checks the decisions block by block against the terrain).

Custom terrains in blobs mode, which pick the first of their rows (from the least to the most common) whose noise reaches its chance, sampled at the scale of that row, are decided a column at a time the same way when they make up the sub surface (`welt_gen::noise_column`, `MixedMaterial.getMaterialColumn`); Java tried the noise of every row for every block. `-Dwelt.native.blobMaterials=false` selects Java. With a sub surface of four rows in blobs mode, terrain generation of 100 tiles of 384 blocks high went from about 29 to 12 seconds and the export from 68 to 48 seconds on one thread, with all 6,400 chunks identical (`BlobMaterialColumnParityTest`).

The rock and netherlike terrains, which also take the first of their noises to exceed its level (stone over cobblestone; glowstone, soul sand or lava over netherrack), are decided the same way when they make up the sub surface; `-Dwelt.native.noiseTerrains=false` selects Java. Each terrain says whether and how it can be decided a column at a time (`Terrain.getSubsurfaceColumn`), so the chunk factory no longer needs to know which ones can. A rock sub surface took terrain generation of the 100 tiles from about 11 to 8 seconds, with identical chunks; rock alternates between its two materials so often that writing the short runs of blocks remains most of the work.

### Reproducible fluid ticks

Exported 1.15+ chunks schedule a tick for fluids that must flow, with a delay of 1 to 30 game ticks so that neighbouring fluid blocks do not all update at once. The delay used to come from a shared unseeded random generator, so two exports of the same world never wrote the same chunks. It is now derived from the position by a hash, which spreads neighbouring blocks just as well (`ScheduledTicksTest`). A single-threaded 1.18 export of the generated test world is now reproducible within one JVM. Some plant properties, such as the age of the top of kelp and the facing of some plants, still come from shared random generators.
