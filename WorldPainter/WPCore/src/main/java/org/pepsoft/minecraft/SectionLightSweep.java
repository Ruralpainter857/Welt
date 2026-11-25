package org.pepsoft.minecraft;

import org.pepsoft.util.PackedArrayCube;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.LongAdder;

import static org.pepsoft.minecraft.Constants.MC_DISTANCE;
import static org.pepsoft.minecraft.Constants.MC_WATER;
import static org.pepsoft.minecraft.Material.AIR;
import static org.pepsoft.minecraft.Material.DISTANCE;

/**
 * The first, complete sweep of the second pass of the export light calculation over one 1.18+ chunk, in one native
 * transaction.
 *
 * <p>{@code BlockPropertiesCalculator.secondPass()} starts by visiting every block of the dirty area chunk by chunk,
 * recalculating each block from its six neighbours, with every change visible to the blocks visited after it. During
 * its part of that sweep a chunk only changes its own blocks, and of the other chunks it only reads the blocks along
 * the faces of the four chunks around it, which do not change meanwhile. So the chunk and those faces are described
 * to Rust, which repeats the sweep in the same block order, and the changes are then applied here exactly as the
 * chunk's own setters would have made them: the same sections and light arrays are created, and leaf distances are
 * set in the original order.
 *
 * <p>The frame layout is defined by {@code welt_export::light_sweep}.
 */
public final class SectionLightSweep {
    private SectionLightSweep() {
        // Utility class
    }

    /** Receives the blocks that changed, a section at a time. */
    @FunctionalInterface
    public interface ChangedBlocks {
        /**
         * @param x The X coordinate of the lowest corner of the section.
         * @param y The Y coordinate of the lowest corner of the section.
         * @param z The Z coordinate of the lowest corner of the section.
         * @param blocks One bit per block of the section, block {@code (y << 8) | (z << 4) | x}, set for the blocks that
         *     changed. Only valid during the call.
         */
        void changed(int x, int y, int z, long[] blocks);
    }

    /**
     * Sweep the part of a chunk within the specified bounds.
     *
     * @param world The world the chunk belongs to, from which the faces of the neighbouring chunks are read.
     * @param chunkBacked Whether the light and materials {@code world} reports are exactly those of the chunks it
     *     returns from {@link MinecraftWorld#getChunk(int, int)}, so that they may be read from those chunks directly.
     * @param bottom The lowest height to sweep.
     * @param top The highest height to sweep.
     * @param minX The lowest X coordinate within the chunk to sweep.
     * @param maxX The highest X coordinate within the chunk to sweep, plus one.
     * @param minZ The lowest Z coordinate within the chunk to sweep.
     * @param maxZ The highest Z coordinate within the chunk to sweep, plus one.
     * @param changedBlocks Receives each block that changed.
     * @return {@code true} if the chunk was swept, or {@code false} if it could not be described, in which case nothing
     *     has been changed and it must take the Java sweep.
     */
    public static boolean sweep(MC118AnvilChunk chunk, MinecraftWorld world, boolean chunkBacked, int bottom, int top,
                                int minX, int maxX, int minZ, int maxZ, boolean skyLight, boolean blockLight,
                                boolean leafDistance, int waterOpacity, ChangedBlocks changedBlocks) {
        final int minHeight = chunk.minHeight, maxHeight = chunk.maxHeight;
        if (chunk.readOnly || ((minHeight & 15) != 0) || ((maxHeight & 15) != 0) || (bottom < minHeight)
                || (top >= maxHeight) || (bottom > top) || ((top - bottom) >= MAX_ROWS)
                || (! NativeSlices.isLightSweepAvailable())) {
            return false;
        }
        final int firstLevel = Math.max(bottom - 1, minHeight) >> 4, lastLevel = Math.min(top + 1, maxHeight - 1) >> 4;
        final int count = lastLevel - firstLevel + 1, rows = top - bottom + 1;
        if (count > MAX_SECTIONS) {
            return false;
        }
        final int sections = HEADER + 4 * rows * 16 * FACE_ENTRY, length = sections + count * SECTION;
        final ByteBuffer frame = frame(length);
        final int airCode = code(AIR, waterOpacity);
        for (int index = 0; index < count; index++) {
            final MC118AnvilChunk.Section section = chunk.sections[firstLevel + index + chunk.undergroundSections];
            final int base = sections + index * SECTION;
            if (section == null) {
                frame.putInt(base, KIND_ABSENT).putInt(base + 8, 0);
                continue;
            }
            int state = STATE_PRESENT;
            if (section.packedMaterials != null) {
                return false;
            } else if (section.singleMaterial != null) {
                frame.putInt(base, KIND_UNIFORM).putInt(base + 4, code(section.singleMaterial, waterOpacity));
            } else {
                final PackedArrayCube<Material> materials = section.materials;
                final int size = materials.getCompactPaletteSize();
                if (size < 1) {
                    return false;
                }
                frame.putInt(base, KIND_INDEXED).putInt(base + 4, size);
                for (int i = 0; i < size; i++) {
                    final Material material = materials.getCompactPaletteValue(i);
                    frame.putInt(base + PALETTE + i * 4, (material != null) ? code(material, waterOpacity) : airCode);
                }
                materials.copyCompactIndexesTo(frame, base + INDEXES);
            }
            if (section.skyLight != null) {
                state |= STATE_SKY;
                frame.put(base + SKY, section.skyLight);
            }
            if (section.blockLight != null) {
                state |= STATE_BLOCK;
                frame.put(base + BLOCK, section.blockLight);
            }
            frame.putInt(base + 8, state);
        }
        final int chunkX = chunk.getxPos(), chunkZ = chunk.getzPos();
        writeFaces(frame, world, chunkBacked, chunkX, chunkZ, bottom, top, leafDistance);
        frame.putInt(0, MAGIC).putInt(4, count).putInt(8, firstLevel).putInt(12, minHeight).putInt(16, maxHeight)
                .putInt(20, bottom).putInt(24, top).putInt(28, chunk.highestSectionWithSkylight)
                .putInt(32, (skyLight ? 1 : 0) | (blockLight ? 2 : 0) | (leafDistance ? 4 : 0) | ((waterOpacity == 1) ? 8 : 0))
                .putInt(36, airCode).putInt(40, minX).putInt(44, maxX).putInt(48, minZ).putInt(52, maxZ);
        if (! NativeSlices.secondLightSweep(frame, length)) {
            return false;
        }

        for (int index = 0; index < count; index++) {
            final int base = sections + index * SECTION, state = frame.getInt(base + 8);
            if ((state & STATE_PRESENT) == 0) {
                continue;
            }
            final int slot = firstLevel + index + chunk.undergroundSections;
            if ((state & STATE_CREATED) != 0) {
                chunk.sections[slot] = new MC118AnvilChunk.Section((byte) (firstLevel + index));
            }
            final MC118AnvilChunk.Section section = chunk.sections[slot];
            if ((state & STATE_SKY_ALLOCATED) != 0) {
                section.skyLight = new byte[MC118AnvilChunk.LIGHT_ARRAY_SIZE];
            }
            if (section.skyLight != null) {
                frame.get(base + SKY, section.skyLight);
            }
            if ((state & STATE_BLOCK_ALLOCATED) != 0) {
                section.blockLight = new byte[MC118AnvilChunk.LIGHT_ARRAY_SIZE];
            }
            if (section.blockLight != null) {
                frame.get(base + BLOCK, section.blockLight);
            }
        }
        chunk.highestSectionWithSkylight = frame.getInt(28);
        if (frame.getInt(60) > 0) {
            // The distances of the swept sections are copied out at once, and applied in the order of the sweep, so
            // that new materials join the section palettes in the same order
            final int firstSwept = (bottom >> 4) - firstLevel, sweptSections = (top >> 4) - firstLevel - firstSwept + 1;
            byte[] distances = LEAF_SCRATCH.get();
            if (distances.length < sweptSections * 4096) {
                distances = new byte[sweptSections * 4096];
                LEAF_SCRATCH.set(distances);
            }
            for (int index = 0; index < sweptSections; index++) {
                frame.get(sections + (firstSwept + index) * SECTION + LEAF, distances, index * 4096, 4096);
            }
            Material lastMaterial = null, lastResult = null;
            int lastDistance = 0;
            for (int y = top; y >= bottom; y--) {
                final int base = (((y >> 4) - firstLevel - firstSwept) << 12) + ((y & 15) << 8);
                for (int z = minZ; z < maxZ; z++) {
                    for (int x = minX; x < maxX; x++) {
                        final int distance = distances[base + (z << 4) + x];
                        if (distance != 0) {
                            final Material material = chunk.getMaterial(x, y, z);
                            if ((material != lastMaterial) || (distance != lastDistance)) {
                                lastMaterial = material;
                                lastDistance = distance;
                                lastResult = material.withProperty(DISTANCE, distance);
                            }
                            chunk.setMaterial(x, y, z, lastResult);
                        }
                    }
                }
            }
        }
        if (frame.getInt(56) > 0) {
            final int worldX = chunkX << 4, worldZ = chunkZ << 4;
            final long[] blocks = CHANGED_SCRATCH.get();
            for (int index = 0; index < count; index++) {
                final int base = sections + index * SECTION + CHANGED;
                long any = 0;
                for (int word = 0; word < 64; word++) {
                    blocks[word] = frame.getLong(base + (word << 3));
                    any |= blocks[word];
                }
                if (any != 0) {
                    changedBlocks.changed(worldX, (firstLevel + index) << 4, worldZ, blocks);
                }
            }
        }
        COMPLETED.increment();
        return true;
    }

    /** The number of chunks swept natively, for tests and diagnostics. */
    public static long completedSweeps() {
        return COMPLETED.sum();
    }

    /**
     * The sky light, block light and leaf distance of the blocks along the four faces of the chunk, as
     * {@code BlockPropertiesCalculator} would read them.
     */
    private static void writeFaces(ByteBuffer frame, MinecraftWorld world, boolean chunkBacked, int chunkX, int chunkZ,
                                   int bottom, int top, boolean leafDistance) {
        final int rows = top - bottom + 1;
        for (int face = 0; face < 4; face++) {
            final int neighbourX = chunkX + FACE_DX[face], neighbourZ = chunkZ + FACE_DZ[face];
            final Chunk neighbour = chunkBacked ? world.getChunk(neighbourX, neighbourZ) : null;
            final MC118AnvilChunk direct = (neighbour instanceof MC118AnvilChunk) ? (MC118AnvilChunk) neighbour : null;
            if (chunkBacked && (neighbour == null)) {
                // A missing chunk reads as dark air
                for (int row = 0; row < rows; row++) {
                    for (int i = 0; i < 16; i++) {
                        final int entry = HEADER + ((face * rows + row) * 16 + i) * FACE_ENTRY;
                        frame.put(entry, (byte) 0).put(entry + 1, (byte) 0).put(entry + 2, (byte) 7);
                    }
                }
                continue;
            }
            if (direct != null) {
                writeFace(frame, face, rows, direct, bottom, top, leafDistance);
                continue;
            }
            for (int y = bottom; y <= top; y++) {
                final int row = y - bottom;
                for (int i = 0; i < 16; i++) {
                    // The block in the neighbouring chunk next to position i along the face
                    final int xInChunk = (face == 0) ? 15 : ((face == 1) ? 0 : i);
                    final int zInChunk = (face == 2) ? 15 : ((face == 3) ? 0 : i);
                    final int entry = HEADER + ((face * rows + row) * 16 + i) * FACE_ENTRY;
                    final int sky, block;
                    final Material material;
                    if (neighbour != null) {
                        sky = neighbour.getSkyLightLevel(xInChunk, y, zInChunk);
                        block = neighbour.getBlockLightLevel(xInChunk, y, zInChunk);
                        material = leafDistance ? neighbour.getMaterial(xInChunk, y, zInChunk) : null;
                    } else {
                        final int x = (neighbourX << 4) | xInChunk, z = (neighbourZ << 4) | zInChunk;
                        sky = world.getSkyLightLevel(x, z, y);
                        block = world.getBlockLightLevel(x, z, y);
                        material = leafDistance ? world.getMaterialAt(x, z, y) : null;
                    }
                    frame.put(entry, (byte) sky).put(entry + 1, (byte) block)
                            .put(entry + 2, (byte) ((material != null) ? leafDistanceTo(material) : 7));
                }
            }
        }
    }

    /**
     * One face read straight from the sections of a 1.18+ neighbour, with the same defaults as its getters: sky light
     * above its highest section with sky light, and nothing but air and darkness where a section or array is missing.
     */
    private static void writeFace(ByteBuffer frame, int face, int rows, MC118AnvilChunk neighbour, int bottom, int top,
                                  boolean leafDistance) {
        // The face is assembled in a plain array and copied into the frame at once
        final int length = rows * 16 * FACE_ENTRY;
        byte[] entries = FACE_SCRATCH.get();
        if (entries.length < length) {
            entries = new byte[length];
            FACE_SCRATCH.set(entries);
        }
        Material lastMaterial = null;
        int lastDistance = 7;
        for (int y = bottom; y <= top; y++) {
            final int level = y >> 4, row = y - bottom;
            final MC118AnvilChunk.Section section = neighbour.sections[level + neighbour.undergroundSections];
            final byte[] skyLight = (section != null) ? section.skyLight : null;
            final byte[] blockLight = (section != null) ? section.blockLight : null;
            final int defaultSky = (level > neighbour.highestSectionWithSkylight) ? 15 : 0;
            for (int i = 0; i < 16; i++) {
                final int xInChunk = (face == 0) ? 15 : ((face == 1) ? 0 : i);
                final int zInChunk = (face == 2) ? 15 : ((face == 3) ? 0 : i);
                final int offset = MC118AnvilChunk.blockOffset(xInChunk, y, zInChunk);
                final int entry = (row * 16 + i) * FACE_ENTRY;
                int distance = 7;
                if (leafDistance) {
                    final Material material;
                    if (section == null) {
                        material = AIR;
                    } else if (section.singleMaterial != null) {
                        material = section.singleMaterial;
                    } else {
                        final Material stored = section.materialAt(xInChunk, zInChunk, y & 15);
                        material = (stored != null) ? stored : AIR;
                    }
                    if (material != lastMaterial) {
                        lastMaterial = material;
                        lastDistance = leafDistanceTo(material);
                    }
                    distance = lastDistance;
                }
                entries[entry] = (byte) ((skyLight != null) ? nibble(skyLight, offset) : defaultSky);
                entries[entry + 1] = (byte) ((blockLight != null) ? nibble(blockLight, offset) : 0);
                entries[entry + 2] = (byte) distance;
            }
        }
        frame.put(HEADER + face * length, entries, 0, length);
    }

    /** The scratch space into which each thread copies the changed blocks of a section. */
    private static final ThreadLocal<long[]> CHANGED_SCRATCH = ThreadLocal.withInitial(() -> new long[64]);

    /** The scratch space into which each thread copies the leaf distances of its frames. */
    private static final ThreadLocal<byte[]> LEAF_SCRATCH = ThreadLocal.withInitial(() -> new byte[0]);

    /** The scratch space in which each thread assembles the faces of its frames. */
    private static final ThreadLocal<byte[]> FACE_SCRATCH = ThreadLocal.withInitial(() -> new byte[0]);

    private static int nibble(byte[] array, int offset) {
        final int packed = array[offset >> 1];
        return ((offset & 1) == 0) ? (packed & 0x0f) : ((packed >> 4) & 0x0f);
    }

    /** {@code BlockPropertiesCalculator.getLeafDistanceTo} for a block of known material. */
    private static int leafDistanceTo(Material material) {
        if (material.sustainsLeaves) {
            return 1;
        } else if (material.leafBlock && material.isPropertySet(MC_DISTANCE)) {
            return material.getProperty(DISTANCE) + 1;
        } else {
            return 7;
        }
    }

    /** Everything the sweep needs to know about a material, in one value. */
    private static int code(Material material, int waterOpacity) {
        final int opacity = Math.max(0, Math.min(255, material.containsWater() ? waterOpacity : material.opacity));
        final int distance = (material.leafBlock && material.isPropertySet(MC_DISTANCE)) ? material.getProperty(DISTANCE) : 0;
        if ((distance < 0) || (distance > 15)) {
            throw new IllegalArgumentException("Leaf distance " + distance + " out of range");
        }
        return (material.opaque ? CODE_OPAQUE : 0) | (material.leafBlock ? CODE_LEAF : 0)
                | (material.sustainsLeaves ? CODE_SUSTAINS_LEAVES : 0) | (material.empty ? CODE_EMPTY : 0)
                | (material.isNamed(MC_WATER) ? CODE_WATER : 0) | (opacity << 8) | ((material.blockLight & 15) << 16)
                | (distance << 20);
    }

    private static ByteBuffer frame(int length) {
        ByteBuffer frame = FRAMES.get();
        if (frame.capacity() < length) {
            frame = ByteBuffer.allocateDirect(Math.max(length, frame.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
            FRAMES.set(frame);
        }
        return frame;
    }

    private static final int MAGIC = 0x31534C57, HEADER = 128, SECTION = 13840, MAX_SECTIONS = 64, MAX_ROWS = 1024,
            FACE_ENTRY = 3;
    private static final int PALETTE = 16, INDEXES = 1040, SKY = 5136, BLOCK = 7184, CHANGED = 9232, LEAF = 9744;
    private static final int KIND_ABSENT = 0, KIND_UNIFORM = 1, KIND_INDEXED = 2;
    private static final int STATE_PRESENT = 1, STATE_SKY = 2, STATE_BLOCK = 4, STATE_CREATED = 8,
            STATE_SKY_ALLOCATED = 16, STATE_BLOCK_ALLOCATED = 32;
    private static final int CODE_OPAQUE = 1, CODE_LEAF = 2, CODE_SUSTAINS_LEAVES = 4, CODE_EMPTY = 8, CODE_WATER = 16;
    /** The faces in frame order: west, east, north and south. */
    private static final int[] FACE_DX = {-1, 1, 0, 0}, FACE_DZ = {0, 0, -1, 1};
    private static final LongAdder COMPLETED = new LongAdder();
    private static final ThreadLocal<ByteBuffer> FRAMES = ThreadLocal.withInitial(() ->
            ByteBuffer.allocateDirect(HEADER + 4 * 400 * 16 * FACE_ENTRY + 26 * SECTION).order(ByteOrder.LITTLE_ENDIAN));
}
