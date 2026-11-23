/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.layers.exporters;

import com.google.common.collect.ImmutableMap;
import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.ChunkPaletteBuffer;
import org.pepsoft.minecraft.Material;
import org.pepsoft.util.PerlinNoise;
import org.pepsoft.util.Version;
import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.exporting.AbstractLayerExporter;
import org.pepsoft.worldpainter.exporting.FirstPassLayerExporter;
import org.pepsoft.worldpainter.exporting.SubsurfaceDepths;
import org.pepsoft.worldpainter.layers.Resources;
import org.pepsoft.worldpainter.layers.Void;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;
import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serial;
import java.io.Serializable;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

import static java.lang.Math.floor;
import static org.pepsoft.minecraft.Constants.*;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.util.MathUtils.clamp;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.DefaultPlugin.ATTRIBUTE_MC_VERSION;
import static org.pepsoft.worldpainter.Dimension.Role.CAVE_FLOOR;
import static org.pepsoft.worldpainter.layers.exporters.ResourcesExporter.ResourcesExporterSettings.defaultSettings;

/**
 *
 * @author pepijn
 */
public class ResourcesExporter extends AbstractLayerExporter<Resources> implements FirstPassLayerExporter {
    private static final String NATIVE_PROFILE_PROPERTY = "welt.export.profileResourcesNative";
    private static final AtomicLong NATIVE_PROFILE_PREP_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_CALL_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_COPY_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_RUST_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_RUST_SETUP_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_RUST_SCAN_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_RUST_NOISE_SAMPLES = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_APPLY_NANOS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_CHUNKS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_PALETTE_CHUNKS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_PALETTE_VIEWS = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_PALETTE_VIEW_MISSES = new AtomicLong();
    private static final AtomicLong NATIVE_PROFILE_PALETTE_REJECTIONS = new AtomicLong();

    /** Resets optional, out-of-band timings for the native Resources path. */
    public static void resetNativeProfile() {
        NATIVE_PROFILE_PREP_NANOS.set(0);
        NATIVE_PROFILE_CALL_NANOS.set(0);
        NATIVE_PROFILE_COPY_NANOS.set(0);
        NATIVE_PROFILE_RUST_NANOS.set(0);
        NATIVE_PROFILE_RUST_SETUP_NANOS.set(0);
        NATIVE_PROFILE_RUST_SCAN_NANOS.set(0);
        NATIVE_PROFILE_RUST_NOISE_SAMPLES.set(0);
        NATIVE_PROFILE_APPLY_NANOS.set(0);
        NATIVE_PROFILE_CHUNKS.set(0);
        NATIVE_PROFILE_PALETTE_CHUNKS.set(0);
        NATIVE_PROFILE_PALETTE_VIEWS.set(0);
        NATIVE_PROFILE_PALETTE_VIEW_MISSES.set(0);
        NATIVE_PROFILE_PALETTE_REJECTIONS.set(0);
    }

    /** Returns preparation, JNI-call, result-application nanoseconds and chunk count. */
    public static long[] nativeProfileSnapshot() {
        return new long[]{NATIVE_PROFILE_PREP_NANOS.get(), NATIVE_PROFILE_CALL_NANOS.get(),
                NATIVE_PROFILE_APPLY_NANOS.get(), NATIVE_PROFILE_CHUNKS.get(),
                NATIVE_PROFILE_COPY_NANOS.get(), NATIVE_PROFILE_RUST_NANOS.get(),
                NATIVE_PROFILE_PALETTE_CHUNKS.get(), NATIVE_PROFILE_RUST_SETUP_NANOS.get(),
                NATIVE_PROFILE_RUST_SCAN_NANOS.get(), NATIVE_PROFILE_RUST_NOISE_SAMPLES.get(),
                NATIVE_PROFILE_PALETTE_VIEWS.get(), NATIVE_PROFILE_PALETTE_VIEW_MISSES.get(),
                NATIVE_PROFILE_PALETTE_REJECTIONS.get()};
    }

    public ResourcesExporter(Dimension dimension, Platform platform, ExporterSettings settings) {
        super(dimension, platform, (settings != null) ? settings : defaultSettings(platform, dimension.getAnchor(), dimension.getMinHeight(), dimension.getMaxHeight()), Resources.INSTANCE);
        final ResourcesExporterSettings resourcesSettings = (ResourcesExporterSettings) super.settings;
        final Set<Material> allMaterials = resourcesSettings.getMaterials();
        final List<Material> activeMaterials = new ArrayList<>(allMaterials.size());
        for (Material material: allMaterials) {
            if (resourcesSettings.getChance(material) > 0) {
                activeMaterials.add(material);
            }
        }
        this.activeMaterials = activeMaterials.toArray(new Material[activeMaterials.size()]);
        noiseGenerators = new PerlinNoise[this.activeMaterials.length];
        final long[] seedOffsets = new long[this.activeMaterials.length];
        minLevels = new int[this.activeMaterials.length];
        maxLevels = new int[this.activeMaterials.length];
        chances = new float[this.activeMaterials.length][16];
        for (int i = 0; i < this.activeMaterials.length; i++) {
            noiseGenerators[i] = new PerlinNoise(0);
            seedOffsets[i] = resourcesSettings.getSeedOffset(this.activeMaterials[i]);
            minLevels[i] = resourcesSettings.getMinLevel(this.activeMaterials[i]);
            maxLevels[i] = resourcesSettings.getMaxLevel(this.activeMaterials[i]);
            chances[i] = new float[16];
            for (int j = 0; j < 16; j++) {
                chances[i][j] = PerlinNoise.getLevelForPromillage(Math.min(resourcesSettings.getChance(this.activeMaterials[i]) * j / 8f, 1000f));
            }
        }
        for (int i = 0; i < this.activeMaterials.length; i++) {
            if (noiseGenerators[i].getSeed() != (dimension.getSeed() + seedOffsets[i])) {
                noiseGenerators[i].setSeed(dimension.getSeed() + seedOffsets[i]);
            }
        }
        nativeSeeds = new long[this.activeMaterials.length];
        nativeDirtMaterials = new byte[this.activeMaterials.length];
        nativeFlattenedChances = new float[this.activeMaterials.length * 16];
        for (int i = 0; i < this.activeMaterials.length; i++) {
            nativeSeeds[i] = noiseGenerators[i].getSeed();
            nativeDirtMaterials[i] = (byte) (this.activeMaterials[i].isNamedOneOf(MC_DIRT, MC_GRAVEL) ? 1 : 0);
            System.arraycopy(chances[i], 0, nativeFlattenedChances, i * 16, 16);
        }
        nativePaletteTargets = new Material[this.activeMaterials.length * 2];
        final boolean nether = dimension.getAnchor().dim == DIM_NETHER;
        for (int i = 0; i < this.activeMaterials.length; i++) {
            final Material material = this.activeMaterials[i];
            final Material normalTarget = nether && material.isNamed(MC_GOLD_ORE)
                    ? NETHER_GOLD_ORE : material;
            nativePaletteTargets[i * 2] = normalTarget;
            nativePaletteTargets[i * 2 + 1] = ORE_TO_DEEPSLATE_VARIANT.getOrDefault(
                    material.name, normalTarget);
        }
    }

    @Override
    public void render(Tile tile, Chunk chunk) {
        render(tile, chunk, null);
    }

    @Override
    public void render(Tile tile, Chunk chunk, HeightMap minHeightField) {
        if (renderNativeResources(tile, chunk, minHeightField)) {
            return;
        }
        final int minimumLevel = ((ResourcesExporterSettings) super.settings).getMinimumLevel();
        final int xOffset = (chunk.getxPos() & 7) << 4;
        final int zOffset = (chunk.getzPos() & 7) << 4;
        final boolean coverSteepTerrain = dimension.isCoverSteepTerrain(), nether = (dimension.getAnchor().dim == DIM_NETHER);
        final NativeResourceBuffers buffers = nativeResourceBuffers.get();
        copyResourceLayerColumns(tile, xOffset, zOffset, buffers);
//        int[] counts = new int[256];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                final int localX = xOffset + x, localY = zOffset + z;
                final int worldX = tile.getX() * TILE_SIZE + localX, worldY = tile.getY() * TILE_SIZE + localY;
                final int column = x * 16 + z;
                if (buffers.voidValues[column] != 0) {
                    continue;
                }
                final int resourcesValue = Math.max(minimumLevel, buffers.resourceValues[column]);
                if (resourcesValue > 0) {
                    final int subsurfaceMaxHeight = subsurfaceMaxHeight(tile, chunk, x, z, localX, localY, worldX, worldY,
                            coverSteepTerrain);
                    final double dx = worldX / TINY_BLOBS, dy = worldY / TINY_BLOBS;
                    final double dirtX = worldX / SMALL_BLOBS, dirtY = worldY / SMALL_BLOBS;
                    // Capping to maxY really shouldn't be necessary, but we've had several reports from the wild of
                    // this going higher than maxHeight, so there must be some obscure way in which the terrainHeight
                    // can be raised too high
                    final int minZ = (minHeightField != null) ? (int) floor(minHeightField.getHeight(worldX, worldY)) : this.minZ;
                    for (int y = Math.min(subsurfaceMaxHeight, maxZ); y >= minZ; y--) {
                        final double dz = y / TINY_BLOBS;
                        final double dirtZ = y / SMALL_BLOBS;
                        for (int i = 0; i < activeMaterials.length; i++) {
                            final float chance = chances[i][resourcesValue];
                            if ((chance <= 0.5f)
                                    && (y >= minLevels[i])
                                    && (y <= maxLevels[i])
                                    && (activeMaterials[i].isNamedOneOf(MC_DIRT, MC_GRAVEL)
                                        ? (noiseGenerators[i].getPerlinNoise(dirtX, dirtY, dirtZ) >= chance)
                                        : (noiseGenerators[i].getPerlinNoise(dx, dy, dz) >= chance))) {
//                                counts[oreType]++;
                                final Material existingMaterial = chunk.getMaterial(x, y, z);
                                if (existingMaterial.isNamed(MC_DEEPSLATE) && ORE_TO_DEEPSLATE_VARIANT.containsKey(activeMaterials[i].name)) {
                                    chunk.setMaterial(x, y, z, ORE_TO_DEEPSLATE_VARIANT.get(activeMaterials[i].name));
                                } else if (nether && (activeMaterials[i].isNamed(MC_GOLD_ORE))) {
                                    chunk.setMaterial(x, y, z, NETHER_GOLD_ORE);
                                } else {
                                    chunk.setMaterial(x, y, z, activeMaterials[i]);
                                }
                                break;
                            }
                        }
                    }
                }
            }
        }
//        System.out.println("Tile " + tile.getX() + "," + tile.getY());
//        for (i = 0; i < 256; i++) {
//            if (counts[i] > 0) {
//                System.out.printf("Exported %6d of ore type %3d%n", counts[i], i);
//            }
//        }
//        System.out.println();
    }

    /**
     * Computes the resource-noise decisions in one Rust call. All tile queries
     * and block mutations remain in Java, preserving the historical exporter
     * behavior if native code is disabled or unavailable.
     */
    /**
     * The highest block of the sub surface layer of a column: below the top layer and, if steep terrain is covered,
     * below the lowest neighbouring surface. The chunk factory usually knows it already.
     */
    private int subsurfaceMaxHeight(Tile tile, Chunk chunk, int xInChunk, int zInChunk, int localX, int localY,
                                    int worldX, int worldY, boolean coverSteepTerrain) {
        final int known = SubsurfaceDepths.get(chunk, xInChunk, zInChunk);
        if (known != SubsurfaceDepths.UNKNOWN) {
            return known;
        }
        final int terrainheight = tile.getIntHeight(localX, localY);
        final int topLayerDepth = dimension.getTopLayerDepth(worldX, worldY, terrainheight);
        int subsurfaceMaxHeight = terrainheight - topLayerDepth;
        if (coverSteepTerrain) {
            subsurfaceMaxHeight = Math.min(subsurfaceMaxHeight,
                    Math.min(Math.min(dimension.getIntHeightAt(worldX - 1, worldY, Integer.MAX_VALUE),
                                    dimension.getIntHeightAt(worldX + 1, worldY, Integer.MAX_VALUE)),
                            Math.min(dimension.getIntHeightAt(worldX, worldY - 1, Integer.MAX_VALUE),
                                    dimension.getIntHeightAt(worldX, worldY + 1, Integer.MAX_VALUE))));
        }
        return subsurfaceMaxHeight;
    }

    private boolean renderNativeResources(Tile tile, Chunk chunk, HeightMap minHeightField) {
        if (!Native.isResourcesExportEnabled() || !NativeLoader.areSlicesAvailable()) {
            return false;
        }
        final int minimumLevel = ((ResourcesExporterSettings) super.settings).getMinimumLevel();
        final int xOffset = (chunk.getxPos() & 7) << 4;
        final int zOffset = (chunk.getzPos() & 7) << 4;
        final NativeResourceBuffers buffers = nativeResourceBuffers.get();
        final int[] columnMinZ = buffers.columnMinZ;
        final int[] columnMaxZ = buffers.columnMaxZ;
        final int[] resourceValues = buffers.resourceValues;
        final double[] tinyX = buffers.tinyX, tinyY = buffers.tinyY;
        final double[] dirtX = buffers.dirtX, dirtY = buffers.dirtY;
        final boolean profile = Boolean.getBoolean(NATIVE_PROFILE_PROPERTY);
        final long preparationStart = profile ? System.nanoTime() : 0L;
        copyResourceLayerColumns(tile, xOffset, zOffset, buffers);
        int effectiveMinZ = Integer.MAX_VALUE;
        int effectiveMaxZ = Integer.MIN_VALUE;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                final int column = x * 16 + z;
                final int localX = xOffset + x, localY = zOffset + z;
                if (buffers.voidValues[column] != 0) {
                    resourceValues[column] = 0;
                    columnMinZ[column] = this.minZ;
                    columnMaxZ[column] = this.minZ - 1;
                    continue;
                }
                final int resourcesValue = Math.max(minimumLevel, resourceValues[column]);
                resourceValues[column] = resourcesValue;
                if (resourcesValue == 0) {
                    columnMinZ[column] = this.minZ;
                    columnMaxZ[column] = this.minZ - 1;
                    continue;
                }
                final int worldX = tile.getX() * TILE_SIZE + localX;
                final int worldY = tile.getY() * TILE_SIZE + localY;
                final int subsurfaceMaxHeight = subsurfaceMaxHeight(tile, chunk, x, z, localX, localY, worldX, worldY,
                        dimension.isCoverSteepTerrain());
                tinyX[column] = worldX / TINY_BLOBS;
                tinyY[column] = worldY / TINY_BLOBS;
                dirtX[column] = worldX / SMALL_BLOBS;
                dirtY[column] = worldY / SMALL_BLOBS;
                columnMinZ[column] = minHeightField != null
                        ? (int) floor(minHeightField.getHeight(worldX, worldY)) : this.minZ;
                columnMaxZ[column] = Math.min(subsurfaceMaxHeight, maxZ);
                final int startZ = Math.max(columnMinZ[column], this.minZ);
                if (startZ <= columnMaxZ[column]) {
                    effectiveMinZ = Math.min(effectiveMinZ, startZ);
                    effectiveMaxZ = Math.max(effectiveMaxZ, columnMaxZ[column]);
                }
            }
        }
        if (effectiveMinZ > effectiveMaxZ) {
            if (profile) {
                NATIVE_PROFILE_PREP_NANOS.addAndGet(System.nanoTime() - preparationStart);
                NATIVE_PROFILE_CHUNKS.incrementAndGet();
            }
            return true;
        }
        final long outputLengthLong = 256L * ((long) effectiveMaxZ - effectiveMinZ + 1L);
        if (outputLengthLong <= 0L || outputLengthLong > 1_048_576L) {
            return false;
        }
        final int outputLength = (int) outputLengthLong;
        final byte[] selected = buffers.output(outputLength);
        final boolean nether = dimension.getAnchor().dim == DIM_NETHER;
        final ChunkPaletteBuffer.LivePaletteView paletteView =
                ChunkPaletteBuffer.openLivePaletteView(chunk, effectiveMinZ, effectiveMaxZ,
                        nativePaletteTargets);
        if (profile) {
            (paletteView != null ? NATIVE_PROFILE_PALETTE_VIEWS : NATIVE_PROFILE_PALETTE_VIEW_MISSES)
                    .incrementAndGet();
        }
        if (paletteView != null) {
            final int sectionCount = paletteView.sectionCount();
            final int[][] sectionIndexes = buffers.sectionIndexes;
            final byte[][] paletteFlags = buffers.paletteFlags;
            final int[][] outputPaletteIndexes = buffers.outputPaletteIndexes;
            for (int section = 0; section < sectionCount; section++) {
                sectionIndexes[section] = paletteView.indexes(section);
                final int paletteSize = paletteView.paletteSize(section);
                if (paletteFlags[section] == null || paletteFlags[section].length < paletteSize) {
                    paletteFlags[section] = new byte[paletteSize];
                }
                for (int paletteIndex = 0; paletteIndex < paletteSize; paletteIndex++) {
                    final Material material = paletteView.paletteMaterial(section, paletteIndex);
                    paletteFlags[section][paletteIndex] = (byte) ((material != null
                            && material.isNamed(MC_DEEPSLATE)) ? 1 : 0);
                }
                if (outputPaletteIndexes[section] == null
                        || outputPaletteIndexes[section].length != nativePaletteTargets.length) {
                    outputPaletteIndexes[section] = new int[nativePaletteTargets.length];
                }
                for (int material = 0; material < nativePaletteTargets.length; material++) {
                    outputPaletteIndexes[section][material] =
                            paletteView.paletteIndex(section, nativePaletteTargets[material]);
                }
            }
            final long paletteNativeStart = profile ? System.nanoTime() : 0L;
            if (profile) {
                buffers.nativeProfileNanos[0] = 0L;
                buffers.nativeProfileNanos[1] = 0L;
                buffers.nativeApplyNanos[0] = 0L;
            }
            final boolean paletteApplied;
            try {
                paletteApplied = NativeSlices.resourceMaterialsIntoPalette(effectiveMinZ, effectiveMaxZ,
                    tinyX, tinyY, dirtX, dirtY, columnMinZ, columnMaxZ, resourceValues,
                    nativeSeeds, minLevels, maxLevels, nativeDirtMaterials, nativeFlattenedChances,
                    selected, paletteView.minY(), sectionCount, sectionIndexes, paletteFlags,
                    outputPaletteIndexes, profile ? buffers.nativeProfileNanos : null,
                    profile ? buffers.nativeApplyNanos : null);
            } finally {
                java.util.Arrays.fill(sectionIndexes, 0, sectionCount, null);
            }
            if (paletteApplied) {
                if (profile) {
                    final long nativeEnd = System.nanoTime();
                    NATIVE_PROFILE_PREP_NANOS.addAndGet(paletteNativeStart - preparationStart);
                    NATIVE_PROFILE_CALL_NANOS.addAndGet(nativeEnd - paletteNativeStart);
                    NATIVE_PROFILE_COPY_NANOS.addAndGet(buffers.nativeProfileNanos[0]);
                    NATIVE_PROFILE_RUST_NANOS.addAndGet(buffers.nativeProfileNanos[1]);
                    NATIVE_PROFILE_RUST_SETUP_NANOS.addAndGet(buffers.nativeProfileNanos[2]);
                    NATIVE_PROFILE_RUST_SCAN_NANOS.addAndGet(buffers.nativeProfileNanos[3]);
                    NATIVE_PROFILE_RUST_NOISE_SAMPLES.addAndGet(buffers.nativeProfileNanos[4]);
                    NATIVE_PROFILE_APPLY_NANOS.addAndGet(buffers.nativeApplyNanos[0]);
                    NATIVE_PROFILE_CHUNKS.incrementAndGet();
                    NATIVE_PROFILE_PALETTE_CHUNKS.incrementAndGet();
                }
                return true;
            }
            if (profile) {
                NATIVE_PROFILE_PALETTE_REJECTIONS.incrementAndGet();
            }
        }

        final long nativeStart = profile ? System.nanoTime() : 0L;
        if (!NativeSlices.resourceMaterialsInto(effectiveMinZ, effectiveMaxZ,
                tinyX, tinyY, dirtX, dirtY, columnMinZ, columnMaxZ, resourceValues,
                nativeSeeds, minLevels, maxLevels, nativeDirtMaterials, nativeFlattenedChances,
                selected, profile ? buffers.nativeProfileNanos : null)) {
            return false;
        }
        if (profile) {
            final long nativeEnd = System.nanoTime();
            NATIVE_PROFILE_PREP_NANOS.addAndGet(nativeStart - preparationStart);
            NATIVE_PROFILE_CALL_NANOS.addAndGet(nativeEnd - nativeStart);
            NATIVE_PROFILE_COPY_NANOS.addAndGet(buffers.nativeProfileNanos[0]);
            NATIVE_PROFILE_RUST_NANOS.addAndGet(buffers.nativeProfileNanos[1]);
            NATIVE_PROFILE_RUST_SETUP_NANOS.addAndGet(buffers.nativeProfileNanos[2]);
            NATIVE_PROFILE_RUST_SCAN_NANOS.addAndGet(buffers.nativeProfileNanos[3]);
            NATIVE_PROFILE_RUST_NOISE_SAMPLES.addAndGet(buffers.nativeProfileNanos[4]);
            NATIVE_PROFILE_CHUNKS.incrementAndGet();
        }
        final long applyStart = profile ? System.nanoTime() : 0L;
        final int verticalRange = effectiveMaxZ - effectiveMinZ + 1;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                final int column = x * 16 + z;
                for (int y = Math.min(columnMaxZ[column], effectiveMaxZ);
                     y >= Math.max(columnMinZ[column], effectiveMinZ); y--) {
                    final int materialIndex = (selected[column * verticalRange + y - effectiveMinZ] & 0xff) - 1;
                    if (materialIndex >= 0) {
                        final Material material = activeMaterials[materialIndex];
                        final Material existingMaterial = chunk.getMaterial(x, y, z);
                        if (existingMaterial.isNamed(MC_DEEPSLATE) && ORE_TO_DEEPSLATE_VARIANT.containsKey(material.name)) {
                            chunk.setMaterial(x, y, z, ORE_TO_DEEPSLATE_VARIANT.get(material.name));
                        } else if (nether && material.isNamed(MC_GOLD_ORE)) {
                            chunk.setMaterial(x, y, z, NETHER_GOLD_ORE);
                        } else {
                            chunk.setMaterial(x, y, z, material);
                        }
                    }
                }
            }
        }
        if (profile) {
            NATIVE_PROFILE_APPLY_NANOS.addAndGet(System.nanoTime() - applyStart);
        }
        return true;
    }

    private static void copyResourceLayerColumns(Tile tile, int xOffset, int zOffset,
                                                 NativeResourceBuffers buffers) {
        tile.copyBitLayerValues(Void.INSTANCE, xOffset, zOffset, 16, 16,
                buffers.voidValues, 0);
        tile.copyLayerValues(Resources.INSTANCE, xOffset, zOffset, 16, 16,
                buffers.resourceValues, 0);
    }

//  TODO: resource frequenties onderzoeken met Statistics tool!

    private final Material[] activeMaterials;
    private final PerlinNoise[] noiseGenerators;
    private final int[] minLevels, maxLevels;
    private final float[][] chances;
    private final long[] nativeSeeds;
    private final byte[] nativeDirtMaterials;
    private final float[] nativeFlattenedChances;
    private final Material[] nativePaletteTargets;
    private final ThreadLocal<NativeResourceBuffers> nativeResourceBuffers =
            ThreadLocal.withInitial(NativeResourceBuffers::new);

    private static final class NativeResourceBuffers {
        private final byte[] voidValues = new byte[256];
        private final int[] columnMinZ = new int[256];
        private final int[] columnMaxZ = new int[256];
        private final int[] resourceValues = new int[256];
        private final double[] tinyX = new double[256], tinyY = new double[256];
        private final double[] dirtX = new double[256], dirtY = new double[256];
        private final byte[][] outputs = new byte[8][];
        private final int[][] sectionIndexes = new int[256][];
        private final byte[][] paletteFlags = new byte[256][];
        private final int[][] outputPaletteIndexes = new int[256][];
        private final long[] nativeProfileNanos = new long[5];
        private final long[] nativeApplyNanos = new long[1];
        private int nextOutputSlot;

        private byte[] output(int length) {
            for (byte[] candidate : outputs) {
                if (candidate != null && candidate.length == length) {
                    return candidate;
                }
            }
            final byte[] output = new byte[length];
            outputs[nextOutputSlot++ & 7] = output;
            return output;
        }
    }

    private static final Map<String, Material> ORE_TO_DEEPSLATE_VARIANT = ImmutableMap.of(
            MC_COAL_ORE, DEEPSLATE_COAL_ORE,
            MC_COPPER_ORE, DEEPSLATE_COPPER_ORE,
            MC_LAPIS_ORE, DEEPSLATE_LAPIS_ORE,
            MC_IRON_ORE, DEEPSLATE_IRON_ORE,
            MC_GOLD_ORE, DEEPSLATE_GOLD_ORE,
            MC_REDSTONE_ORE, DEEPSLATE_REDSTONE_ORE,
            MC_DIAMOND_ORE, DEEPSLATE_DIAMOND_ORE,
            MC_EMERALD_ORE, DEEPSLATE_EMERALD_ORE
    );

    private static final Map<Material, Version> VERSION_MAP = ImmutableMap.<Material, Version>builder()
            .put(DIRT,             V_1_1)
            .put(GRAVEL,           V_1_1)
            .put(GOLD_ORE,         V_1_1)
            .put(IRON_ORE,         V_1_1)
            .put(COAL,             V_1_1)
            .put(LAPIS_LAZULI_ORE, V_1_1)
            .put(DIAMOND_ORE,      V_1_1)
            .put(REDSTONE_ORE,     V_1_1)
            .put(STATIONARY_WATER, V_1_1)
            .put(STATIONARY_LAVA,  V_1_1)
            .put(EMERALD_ORE,      V_1_2)
            .put(COPPER_ORE,       V_1_17)
            .put(QUARTZ_ORE,       V_1_1)
            .put(ANCIENT_DEBRIS,   V_1_15).build();

    public static class ResourcesExporterSettings implements ExporterSettings {
        private ResourcesExporterSettings(Map<Material, ResourceSettings> settings) {
            this.settings = settings;
        }

        @Override
        public boolean isApplyEverywhere() {
            return minimumLevel > 0;
        }

        public int getMinimumLevel() {
            return minimumLevel;
        }

        public void setMinimumLevel(int minimumLevel) {
            this.minimumLevel = minimumLevel;
        }
        
        public Set<Material> getMaterials() {
            return settings.keySet();
        }
        
        public int getMinLevel(Material material) {
            return settings.get(material).minLevel;
        }
        
        public void setMinLevel(Material material, int minLevel) {
            settings.get(material).minLevel = minLevel;
        }
        
        public int getMaxLevel(Material material) {
            return settings.get(material).maxLevel;
        }
        
        public void setMaxLevel(Material material, int maxLevel) {
            settings.get(material).maxLevel = maxLevel;
        }
        
        public int getChance(Material material) {
            return settings.get(material).chance;
        }
        
        public void setChance(Material material, int chance) {
            settings.get(material).chance = chance;
        }

        public long getSeedOffset(Material material) {
            return settings.get(material).seedOffset;
        }
        
        @Override
        public Resources getLayer() {
            return Resources.INSTANCE;
        }

        @Override
        public void setMinMaxHeight(int oldMinHeight, int newMinHeight, int oldMaxHeight, int newMaxHeight, HeightTransform transform) {
            for (Material material: settings.keySet()) {
                int maxLevel = settings.get(material).maxLevel;
                if (maxLevel == (oldMaxHeight - 1)) {
                    maxLevel = newMaxHeight - 1;
                } else if (maxLevel > 1) {
                    maxLevel = clamp(newMinHeight, transform.transformHeight(maxLevel), newMaxHeight - 1);
                }
                // TODO: do the same for minLevels? Or do we WANT those to stay put?
                settings.get(material).maxLevel = maxLevel;
            }
        }

        @Override
        public void setPlatform(Platform newPlatform) {
            final Version mcVersion = newPlatform.getAttribute(ATTRIBUTE_MC_VERSION);
            settings.forEach(((material, settings) -> {
                if (! mcVersion.isAtLeast(VERSION_MAP.get(material))) {
                    settings.chance = 0;
                }
            }));
        }

        @Override
        public ResourcesExporterSettings clone() {
            try {
                ResourcesExporterSettings clone = (ResourcesExporterSettings) super.clone();
                clone.settings = new LinkedHashMap<>();
                settings.forEach((material, settings) -> clone.settings.put(material, settings.clone()));
                return clone;
            } catch (CloneNotSupportedException e) {
                throw new RuntimeException(e);
            }
        }

        public static ResourcesExporterSettings defaultSettings(Platform platform, Dimension.Anchor anchor, int minHeight, int maxHeight) {
            final Random random = new Random();
            final Map<Material, ResourceSettings> settings = new HashMap<>();
            final Version mcVersion = platform.getAttribute(ATTRIBUTE_MC_VERSION);
            switch (anchor.dim) {
                case DIM_NORMAL:
                    // TODO make these normal distributions or something else more similar to Minecraft
                    putResource(mcVersion, settings, DIRT,             0,         maxHeight - 1, 57, random.nextLong());
                    putResource(mcVersion, settings, GRAVEL,           minHeight, maxHeight - 1, 28, random.nextLong());
                    putResource(mcVersion, settings, GOLD_ORE,         minHeight,            31,  1, random.nextLong());
                    putResource(mcVersion, settings, IRON_ORE,         minHeight, maxHeight - 1,  6, random.nextLong());
                    putResource(mcVersion, settings, COAL,             0,         maxHeight - 1, 10, random.nextLong());
                    putResource(mcVersion, settings, LAPIS_LAZULI_ORE, minHeight,            31,  1, random.nextLong());
                    putResource(mcVersion, settings, DIAMOND_ORE,      minHeight,            15,  1, random.nextLong());
                    putResource(mcVersion, settings, REDSTONE_ORE,     minHeight,            15,  8, random.nextLong());
                    putResource(mcVersion, settings, STATIONARY_WATER, minHeight, maxHeight - 1,  1, random.nextLong());
                    putResource(mcVersion, settings, STATIONARY_LAVA,  minHeight,            15,  2, random.nextLong());
                    putResource(mcVersion, settings, EMERALD_ORE,      64,        maxHeight - 1,  1, random.nextLong());
                    putResource(mcVersion, settings, COPPER_ORE,       0,         88,             6, random.nextLong());

                    putResource(mcVersion, settings, QUARTZ_ORE,     minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, ANCIENT_DEBRIS, minHeight, maxHeight - 1, 0, random.nextLong());
                    break;
                case DIM_NETHER:
                    putResource(mcVersion, settings, QUARTZ_ORE,     minHeight, maxHeight - 1, 7, random.nextLong());
                    putResource(mcVersion, settings, GOLD_ORE,       minHeight, maxHeight - 1, 3, random.nextLong());
                    putResource(mcVersion, settings, ANCIENT_DEBRIS, minHeight, maxHeight - 1, 1, random.nextLong());

                    putResource(mcVersion, settings, DIRT,             0,         maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, GRAVEL,           minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, IRON_ORE,         minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, COAL,             0,         maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, LAPIS_LAZULI_ORE, minHeight,            31, 0, random.nextLong());
                    putResource(mcVersion, settings, DIAMOND_ORE,      minHeight,            15, 0, random.nextLong());
                    putResource(mcVersion, settings, REDSTONE_ORE,     minHeight,            15, 0, random.nextLong());
                    putResource(mcVersion, settings, STATIONARY_WATER, minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, STATIONARY_LAVA,  minHeight,            15, 0, random.nextLong());
                    putResource(mcVersion, settings, EMERALD_ORE,      64,        maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, COPPER_ORE,       0,                    88, 0, random.nextLong());
                    break;
                case DIM_END:
                    putResource(mcVersion, settings, DIRT,             0,         maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, GRAVEL,           minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, GOLD_ORE,         minHeight,            31, 0, random.nextLong());
                    putResource(mcVersion, settings, IRON_ORE,         minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, COAL,             0,         maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, LAPIS_LAZULI_ORE, minHeight,            31, 0, random.nextLong());
                    putResource(mcVersion, settings, DIAMOND_ORE,      minHeight,            15, 0, random.nextLong());
                    putResource(mcVersion, settings, REDSTONE_ORE,     minHeight,            15, 0, random.nextLong());
                    putResource(mcVersion, settings, STATIONARY_WATER, minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, STATIONARY_LAVA,  minHeight,            15, 0, random.nextLong());
                    putResource(mcVersion, settings, EMERALD_ORE,      64,        maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, COPPER_ORE,       0,                    88, 0, random.nextLong());
                    putResource(mcVersion, settings, QUARTZ_ORE,       minHeight, maxHeight - 1, 0, random.nextLong());
                    putResource(mcVersion, settings, ANCIENT_DEBRIS,   minHeight, maxHeight - 1, 0, random.nextLong());
                    break;
                default:
                    throw new IllegalArgumentException("Dimension " + anchor.dim + " not supported");
            }
            final ResourcesExporterSettings result = new ResourcesExporterSettings(settings);
            if (anchor.role == CAVE_FLOOR) {
                result.setMinimumLevel(0);
            }
            return result;
        }
        
        private static void putResource(Version mcVersion, Map<Material, ResourceSettings> settings, Material material, int minHeight, int maxHeight, int chance, long seedOffset) {
            settings.put(material, new ResourceSettings(material, minHeight, maxHeight, mcVersion.isAtLeast(VERSION_MAP.get(material)) ? chance : 0, seedOffset));
        }
        
        @Serial
        private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
            in.defaultReadObject();
            
            if (version < 1) {
                // Legacy conversions
                // Fix static water and lava
                if (! maxLevels.containsKey(BLK_WATER)) {
                    logger.warn("Fixing water and lava settings");
                    maxLevels.put(BLK_WATER, maxLevels.get(BLK_STATIONARY_WATER));
                    chances.put(BLK_WATER, chances.get(BLK_STATIONARY_WATER));
                    seedOffsets.put(BLK_WATER, seedOffsets.get(BLK_STATIONARY_WATER));
                    maxLevels.put(BLK_LAVA, maxLevels.get(BLK_STATIONARY_LAVA));
                    chances.put(BLK_LAVA, chances.get(BLK_STATIONARY_LAVA));
                    seedOffsets.put(BLK_LAVA, seedOffsets.get(BLK_STATIONARY_LAVA));
                    maxLevels.remove(BLK_STATIONARY_WATER);
                    chances.remove(BLK_STATIONARY_WATER);
                    seedOffsets.remove(BLK_STATIONARY_WATER);
                    maxLevels.remove(BLK_STATIONARY_LAVA);
                    chances.remove(BLK_STATIONARY_LAVA);
                    seedOffsets.remove(BLK_STATIONARY_LAVA);
                }
                if (! maxLevels.containsKey(BLK_EMERALD_ORE)) {
                    maxLevels.put(BLK_EMERALD_ORE, 31);
                    chances.put(BLK_EMERALD_ORE, 0);
                }
                Random random = new Random();
                if (! seedOffsets.containsKey(BLK_EMERALD_ORE)) {
                    seedOffsets.put(BLK_EMERALD_ORE, random.nextLong());
                }
                if (minLevels == null) {
                    minLevels = new HashMap<>();
                    for (int blockType: maxLevels.keySet()) {
                        minLevels.put(blockType, 0);
                    }
                }
                if (! minLevels.containsKey(BLK_QUARTZ_ORE)) {
                    minLevels.put(BLK_QUARTZ_ORE, 0);
                    maxLevels.put(BLK_QUARTZ_ORE, 255);
                    chances.put(BLK_QUARTZ_ORE, 0);
                    seedOffsets.put(BLK_QUARTZ_ORE, random.nextLong());
                }

                // Convert integer-based settings to material-based settings
                settings = new LinkedHashMap<>();
                for (int blockType: maxLevels.keySet()) {
                    Material material = get(blockType);
                    settings.put(material, new ResourceSettings(material, minLevels.get(blockType), maxLevels.get(blockType),
                            chances.get(blockType), seedOffsets.get(blockType)));
                }
                minLevels = null;
                maxLevels = null;
                chances = null;
                seedOffsets = null;
            }
            if (version < 2) {
                // Add new resources
                final Random random = new Random();
                settings.put(COPPER_ORE,     new ResourceSettings(COPPER_ORE,       0,  88, 0, random.nextLong()));
                settings.put(ANCIENT_DEBRIS, new ResourceSettings(ANCIENT_DEBRIS, -64, 319, 0, random.nextLong()));
            }
            if (version < 3) {
                if (settings.containsKey(WATER)) {
                    settings.put(STATIONARY_WATER, settings.get(WATER));
                    settings.remove(WATER);
                }
                if (settings.containsKey(LAVA)) {
                    settings.put(STATIONARY_LAVA, settings.get(LAVA));
                    settings.remove(LAVA);
                }
            }
            version = 3;
        }
        
        private int minimumLevel = 8;
        private Map<Material, ResourceSettings> settings;
        /** @deprecated */
        @Deprecated private Map<Integer, Integer> maxLevels = null;
        /** @deprecated */
        @Deprecated private Map<Integer, Integer> chances = null;
        /** @deprecated */
        @Deprecated private Map<Integer, Long> seedOffsets = null;
        /** @deprecated */
        @Deprecated private Map<Integer, Integer> minLevels = null;
        private int version = 3;

        @Serial
        private static final long serialVersionUID = 1L;
        private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(ResourcesExporter.class);
    }

    static class ResourceSettings implements Serializable, Cloneable {
        ResourceSettings(Material material, int minLevel, int maxLevel, int chance, long seedOffset) {
            this.material = material;
            this.minLevel = minLevel;
            this.maxLevel = maxLevel;
            this.chance = chance;
            this.seedOffset = seedOffset;
        }

        @Override
        public ResourceSettings clone() {
            try {
                return (ResourceSettings) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new InternalError(e);
            }
        }

        Material material;
        int minLevel, maxLevel, chance;
        long seedOffset;

        @Serial
        private static final long serialVersionUID = 1L;
    }
}
