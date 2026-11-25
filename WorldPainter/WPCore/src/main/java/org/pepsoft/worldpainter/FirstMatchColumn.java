package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.util.Arrays;
import java.util.List;

/**
 * The materials of a terrain that takes the material of the first of several noises to exceed its level, and a default
 * material where none does, decided natively for whole columns of blocks (see
 * {@link NativeSlices#noiseColumn(long[], float[], double[], float, int, int, int, int, byte[])}).
 */
final class FirstMatchColumn {
    /**
     * @param feature The {@link NativeFeatures} switch of the native path.
     * @param seedOffsets The offsets from the world seed of the seeds of the noises, in the order they are tried.
     * @param thresholds The value each noise must reach.
     * @param blobSize The value block coordinates are divided by, in single precision, before sampling.
     * @param materials The default material, then the material of each noise.
     */
    FirstMatchColumn(String feature, long[] seedOffsets, float[] thresholds, float blobSize, List<Material> materials) {
        if ((thresholds.length != seedOffsets.length) || (materials.size() != seedOffsets.length + 1)) {
            throw new IllegalArgumentException("One threshold and one material per noise required");
        }
        this.feature = feature;
        this.seedOffsets = seedOffsets.clone();
        this.thresholds = thresholds.clone();
        this.blobSize = blobSize;
        this.materials = List.copyOf(materials);
        scales = new double[seedOffsets.length];
        Arrays.fill(scales, 1.0);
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
            seeds = new Seeds(seed, noiseSeeds);
            this.seeds = seeds;
        }
        return NativeSlices.noiseColumn(seeds.noiseSeeds, thresholds, scales, blobSize, x, y, zFrom, zTo, indices)
                ? materials : null;
    }

    /**
     * The lowest single precision value that is greater than {@code level}, as the terrains compare their noise: a value
     * exceeds the level exactly when it reaches this threshold.
     */
    static float above(double level) {
        final float threshold = (float) level;
        return (threshold > level) ? threshold : Math.nextUp(threshold);
    }

    private final String feature;
    private final long[] seedOffsets;
    private final float[] thresholds;
    private final double[] scales;
    private final float blobSize;
    private final List<Material> materials;
    private volatile Seeds seeds;

    /** The seeds of the noises for one world seed. */
    private record Seeds(long seed, long[] noiseSeeds) {}
}
