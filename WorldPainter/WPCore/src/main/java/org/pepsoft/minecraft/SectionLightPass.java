package org.pepsoft.minecraft;

import org.pepsoft.util.PackedArrayCube;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.pepsoft.minecraft.Constants.MC_DISTANCE;
import static org.pepsoft.minecraft.Material.AIR;

/**
 * The first pass of the export light calculation for a 1.18+ chunk, in one native transaction.
 *
 * <p>The pass describes the chunk's sections and light arrays to Rust, which computes the light values exactly as
 * {@code BlockPropertiesCalculator.firstPass(Chunk)} does, in the same block order, and reports which sections and
 * light arrays that would have created along the way. Those are then created here exactly as the chunk's own setters
 * would have, so the chunk ends up identical. Leaf distances are cleared beforehand through the chunk, with the same
 * calls in the same order as the Java pass; that does not depend on light, and repeating it finds nothing more to do.
 *
 * <p>The frame layout is defined by {@code welt_export::light_pass}.
 */
public final class SectionLightPass {
    private SectionLightPass() {
        // Utility class
    }

    /**
     * Run the first light pass on a chunk.
     *
     * @return The low and high marks of the volume the following passes must visit, or {@code null} if the chunk
     *     could not be described, in which case it must take the Java pass. Leaf distances may already have been
     *     cleared then.
     */
    public static int[] firstPass(MC118AnvilChunk chunk, int highestNonAirBlock, int minHeight, int maxHeight,
                                  boolean skyLight, boolean blockLight, boolean leafDistance, int waterOpacity) {
        if (chunk.readOnly || (chunk.minHeight != minHeight) || (chunk.maxHeight != maxHeight)
                || ((minHeight & 15) != 0) || ((maxHeight & 15) != 0) || (! NativeSlices.isLightPassAvailable())) {
            return null;
        }
        int scanTop = Math.max(minHeight - 1, Math.min(highestNonAirBlock, maxHeight - 1));
        scanTop = (((scanTop >> 4) + 1) << 4) - 1;
        if (scanTop < minHeight) {
            return new int[] {maxHeight - 1, minHeight};
        }
        final int firstLevel = minHeight >> 4, count = (scanTop >> 4) - firstLevel + 1;
        if (count > MAX_SECTIONS) {
            return null;
        }
        if (leafDistance) {
            clearLeafDistances(chunk, firstLevel, count);
        }

        final int length = HEADER + count * SECTION;
        final ByteBuffer frame = FRAMES.get();
        final int airCode = code(AIR, waterOpacity);
        frame.putInt(0, MAGIC).putInt(4, count).putInt(8, firstLevel).putInt(12, minHeight).putInt(16, maxHeight)
                .putInt(20, scanTop).putInt(24, chunk.highestSectionWithSkylight)
                .putInt(28, (skyLight ? 1 : 0) | (blockLight ? 2 : 0) | (leafDistance ? 4 : 0)).putInt(32, airCode);
        for (int index = 0; index < count; index++) {
            final MC118AnvilChunk.Section section = chunk.sections[firstLevel + index + chunk.undergroundSections];
            final int base = HEADER + index * SECTION;
            if (section == null) {
                frame.putInt(base, KIND_ABSENT).putInt(base + 8, 0);
                continue;
            }
            int state = STATE_PRESENT;
            if (section.packedMaterials != null) {
                return null;
            } else if (section.singleMaterial != null) {
                frame.putInt(base, KIND_UNIFORM).putInt(base + 4, code(section.singleMaterial, waterOpacity));
            } else {
                final PackedArrayCube<Material> materials = section.materials;
                final int size = materials.getCompactPaletteSize();
                if (size < 1) {
                    return null;
                }
                frame.putInt(base, KIND_INDEXED).putInt(base + 4, size);
                for (int i = 0; i < size; i++) {
                    final Material material = materials.getCompactPaletteValue(i);
                    frame.putShort(base + PALETTE + i * 2, (short) ((material != null) ? code(material, waterOpacity) : airCode));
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
        if (! NativeSlices.firstLightPass(frame, length)) {
            return null;
        }

        for (int index = 0; index < count; index++) {
            final int base = HEADER + index * SECTION, state = frame.getInt(base + 8);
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
        chunk.highestSectionWithSkylight = frame.getInt(24);
        COMPLETED.increment();
        return new int[] {frame.getInt(36), frame.getInt(40)};
    }

    /** The number of chunks that took the native pass, for tests and diagnostics. */
    public static long completedPasses() {
        return COMPLETED.sum();
    }

    /** Clear explicit leaf distances, top to bottom and then by x and z, as the Java pass does. */
    private static void clearLeafDistances(MC118AnvilChunk chunk, int firstLevel, int count) {
        for (int index = count - 1; index >= 0; index--) {
            final int level = firstLevel + index;
            if (! mayHoldLeafDistances(chunk.sections[level + chunk.undergroundSections])) {
                continue;
            }
            for (int y = (level << 4) + 15; y >= (level << 4); y--) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        final Material material = chunk.getMaterial(x, y, z);
                        if (material.leafBlock && material.isPropertySet(MC_DISTANCE)) {
                            chunk.setMaterial(x, y, z, material.withoutProperty(MC_DISTANCE));
                        }
                    }
                }
            }
        }
    }

    private static boolean mayHoldLeafDistances(MC118AnvilChunk.Section section) {
        if (section == null) {
            return false;
        } else if ((section.packedMaterials == null) && (section.singleMaterial != null)) {
            return hasLeafDistance(section.singleMaterial);
        } else if ((section.packedMaterials == null) && (section.materials.getCompactPaletteSize() > 0)) {
            final PackedArrayCube<Material> materials = section.materials;
            for (int i = materials.getCompactPaletteSize() - 1; i >= 0; i--) {
                final Material material = materials.getCompactPaletteValue(i);
                if ((material != null) && hasLeafDistance(material)) {
                    return true;
                }
            }
            return false;
        } else {
            // Not cheap to rule out
            return true;
        }
    }

    private static boolean hasLeafDistance(Material material) {
        return material.leafBlock && material.isPropertySet(MC_DISTANCE);
    }

    /** Opacity (including the platform's water opacity), emitted light, leaves and opaqueness in one value. */
    private static int code(Material material, int waterOpacity) {
        final int opacity = Math.max(0, Math.min(255, material.containsWater() ? waterOpacity : material.opacity));
        return (material.opaque ? 1 : 0) | (material.leafBlock ? 2 : 0) | ((material.blockLight & 15) << 2) | (opacity << 8);
    }

    private static final int MAGIC = 0x31504C57, HEADER = 64, SECTION = 8720, MAX_SECTIONS = 64;
    private static final int PALETTE = 16, INDEXES = 528, SKY = 4624, BLOCK = 6672;
    private static final int KIND_ABSENT = 0, KIND_UNIFORM = 1, KIND_INDEXED = 2;
    private static final int STATE_PRESENT = 1, STATE_SKY = 2, STATE_BLOCK = 4, STATE_CREATED = 8,
            STATE_SKY_ALLOCATED = 16, STATE_BLOCK_ALLOCATED = 32;
    private static final java.util.concurrent.atomic.LongAdder COMPLETED = new java.util.concurrent.atomic.LongAdder();
    private static final ThreadLocal<ByteBuffer> FRAMES = ThreadLocal.withInitial(() ->
            ByteBuffer.allocateDirect(HEADER + MAX_SECTIONS * SECTION).order(ByteOrder.LITTLE_ENDIAN));
}
