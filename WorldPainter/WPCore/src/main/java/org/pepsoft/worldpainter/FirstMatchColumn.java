package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.util.List;

/**
 * The materials of a terrain or mixed material that takes the material of the first of several noises to reach its
 * threshold, and a default material where none does, decided natively for whole columns of blocks (see
 * {@link NativeSlices#noiseColumn}).
 */
final class FirstMatchColumn {
    /**
     * @param feature The {@link NativeFeatures} switch of the native path.
     * @param noises The noises, in the order they are tried.
     * @param materials The default material, then the material of each noise.
     */
    FirstMatchColumn(String feature, List<Noise> noises, List<Material> materials) {
        if (noises.isEmpty() || (materials.size() != noises.size() + 1)) {
            throw new IllegalArgumentException("At least one noise and one material per noise required");
        }
        this.feature = feature;
        this.materials = List.copyOf(materials);
        final int count = noises.size();
        seedOffsets = new long[count];
        thresholds = new float[count];
        blobSizes = new float[count];
        scales = new double[count];
        tops = new int[count];
        rises = new float[count];
        for (int i = 0; i < count; i++) {
            final Noise noise = noises.get(i);
            seedOffsets[i] = noise.seedOffset;
            thresholds[i] = noise.threshold;
            blobSizes[i] = noise.blobSize;
            scales[i] = noise.scale;
            tops[i] = noise.top;
            rises[i] = noise.rise;
        }
    }

    /**
     * Decide the materials of the blocks of a column from {@code zFrom} to {@code zTo} inclusive, as indices into the
     * returned list, one per block, lowest first.
     *
     * @return The materials by index, or {@code null} if the column cannot be decided natively, in which case
     * {@code indices} is unchanged.
     */
    List<Material> decide(long seed, int x, int y, int zFrom, int zTo, byte[] indices) {
        if (! NativeFeatures.isEnabled(feature)) {
            return null;
        }
        Seeds seeds = this.seeds;
        if ((seeds == null) || (seeds.seed != seed)) {
            final long[] noiseSeeds = new long[seedOffsets.length];
            for (int i = 0; i < noiseSeeds.length; i++) {
                noiseSeeds[i] = seed + seedOffsets[i];
            }
            seeds = new Seeds(seed, noiseSeeds, NoiseProgram.of(noiseSeeds, thresholds, blobSizes, scales, tops, rises));
            this.seeds = seeds;
        }
        if (seeds.program != null) {
            final boolean decided = NativeSlices.noiseProgramColumn(seeds.program.handle, x, y, zFrom, zTo, indices);
            java.lang.ref.Reference.reachabilityFence(seeds.program);
            return decided ? materials : null;
        }
        return NativeSlices.noiseColumn(seeds.noiseSeeds, thresholds, blobSizes, scales, tops, rises, x, y, zFrom, zTo,
                indices) ? materials : null;
    }

    /**
     * The lowest single precision value that is greater than {@code level}, as the terrains compare their noise: a value
     * exceeds the level exactly when it reaches this threshold.
     */
    static float above(double level) {
        final float threshold = (float) level;
        return (threshold > level) ? threshold : Math.nextUp(threshold);
    }

    /**
     * One noise of a column: it is seeded with the world seed plus {@code seedOffset}, and a block at {@code v} along an
     * axis is sampled at {@code (double) (v / blobSize) / scale}. It is tried up to height {@code top} inclusive, and
     * takes a block where its value is at least {@code threshold}, plus {@code z * z / rise} at height {@code z} if
     * {@code rise} is not zero.
     */
    record Noise(long seedOffset, float threshold, float blobSize, double scale, int top, float rise) {
        /** A noise tried at every height against a fixed threshold, unscaled. */
        static Noise of(long seedOffset, float threshold, float blobSize) {
            return new Noise(seedOffset, threshold, blobSize, 1.0, Integer.MAX_VALUE, 0f);
        }
    }

    private final String feature;
    private final long[] seedOffsets;
    private final float[] thresholds, blobSizes, rises;
    private final double[] scales;
    private final int[] tops;
    private final List<Material> materials;
    private volatile Seeds seeds;

    /**
     * The seeds of the noises for one world seed, and the noises kept natively with them, so that a column is decided
     * from its position alone, or {@code null} if the native library cannot keep them.
     */
    private record Seeds(long seed, long[] noiseSeeds, NoiseProgram program) {}

    /** Noises kept in native memory, released once unreachable. */
    private static final class NoiseProgram {
        private NoiseProgram(long handle) {
            this.handle = handle;
            CLEANER.register(this, () -> NativeSlices.releaseNoiseProgram(handle));
        }

        static NoiseProgram of(long[] seeds, float[] thresholds, float[] blobSizes, double[] scales, int[] tops,
                               float[] rises) {
            final long handle = NativeSlices.noiseProgram(seeds, thresholds, blobSizes, scales, tops, rises);
            return (handle != 0) ? new NoiseProgram(handle) : null;
        }

        final long handle;
    }

    private static final java.lang.ref.Cleaner CLEANER = java.lang.ref.Cleaner.create();
}
