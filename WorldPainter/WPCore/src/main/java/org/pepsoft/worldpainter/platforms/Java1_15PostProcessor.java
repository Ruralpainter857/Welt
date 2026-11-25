package org.pepsoft.worldpainter.platforms;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.util.Box;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.worldpainter.exporting.ExportSettings;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.worldpainter.exporting.PostProcessor;
import org.pepsoft.worldpainter.exporting.WorldRegion;
import org.pepsoft.worldpainter.objects.MinecraftWorldObject;
import org.pepsoft.worldpainter.platforms.JavaExportSettings.FloatMode;

import com.google.common.collect.ImmutableSet;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import static org.pepsoft.minecraft.Constants.*;
import static org.pepsoft.minecraft.Material.*;

/**
 * Helper class which can post process a fully rendered Minecraft 1.15 or later
 * map to make sure it doesn't violate any Minecraft rules.
 *
 * Created by Pepijn Schmitz on 15-06-15.
 */
public class Java1_15PostProcessor extends PostProcessor {
    /**
     * Post process (part of) a {@link MinecraftWorld} to make sure it conforms
     * to Minecraft's rules. For instance:
     *
     * <ul><li>Remove plants that are on the wrong underground or floating
     * in air.
     * <li>Change the lowest block of a column of Sand to Sandstone.
     * <li>Remove snow on top of blocks which don't support snow, or floating in
     * air.
     * <li>Change covered grass and mycelium blocks to dirt.
     * </ul>
     *
     * @param minecraftWorld The {@code MinecraftWorld} to post process.
     * @param volume The three dimensional area of the world to post process.
     * @param exportSettings The export settings to apply.
     * @param progressReceiver The optional progress receiver to which to report
     *                         progress. May be {@code null}.
     * @throws ProgressReceiver.OperationCancelled If the progress receiver
     * threw an {@code OperationCancelled} exception.
     */
    @Override
    public void postProcess(MinecraftWorld minecraftWorld, Box volume, ExportSettings exportSettings, ProgressReceiver progressReceiver) throws ProgressReceiver.OperationCancelled {
        if (! enabled) {
            return;
        }
        if (progressReceiver != null) {
            progressReceiver.setMessage("Post processing exported blocks (first pass)");
        }
        final int x1, y1, x2, y2, minZ, maxZ;
        final JavaExportSettings settings = (exportSettings instanceof JavaExportSettings) ? (JavaExportSettings) exportSettings : new JavaExportSettings();
        final FloatMode sandMode = "false".equalsIgnoreCase(System.getProperty("org.pepsoft.worldpainter.supportSand")) ? FloatMode.LEAVE_FLOATING : settings.sandMode;
        final FloatMode gravelMode = settings.gravelMode;
        final FloatMode cementMode = settings.cementMode;
        final FloatMode waterMode = settings.waterMode;
        final FloatMode lavaMode = settings.lavaMode;
        final boolean flowLava = settings.flowLava, flowWater = settings.flowWater,
                makeAllLeavesPersistent = settings.makeAllLeavesPersistent, leavePlants = settings.leavePlants;
        if (minecraftWorld instanceof MinecraftWorldObject) {
            // Special support for MinecraftWorldObjects to constrain the area further
            Box objectVolume = ((MinecraftWorldObject) minecraftWorld).getVolume();
            objectVolume.intersect(volume);
            if (objectVolume.isEmpty()) {
                // The specified area does not intersect the volume encompassed by the minecraftWorld. Weird, but it
                // means we have nothing to do
                return;
            } else {
                x1 = objectVolume.getX1();
                x2 = objectVolume.getX2() - 1;
                y1 = objectVolume.getY1();
                y2 = objectVolume.getY2() - 1;
                minZ = objectVolume.getZ1();
                maxZ = objectVolume.getZ2() - 1;
            }
        } else {
            x1 = volume.getX1();
            y1 = volume.getY1();
            x2 = volume.getX2() - 1;
            y2 = volume.getY2() - 1;
            minZ = volume.getZ1();
            maxZ = volume.getZ2() - 1;
        }

        // Pass 1. The columns are visited chunk by chunk, which keeps the blocks being worked on in the processor
        // caches. Each column still finds the columns to its west and north already processed and those to its east and
        // south not yet, as it would going row by row, so the outcome is the same.
        final BlockRules rules = new BlockRules(minecraftWorld, sandMode, gravelMode, cementMode, waterMode, lavaMode,
                makeAllLeavesPersistent, leavePlants);
        for (int chunkX = x1 >> 4; chunkX <= (x2 >> 4); chunkX++) {
            final int fromX = Math.max(x1, chunkX << 4), toX = Math.min(x2, (chunkX << 4) | 15);
            for (int chunkY = y1 >> 4; chunkY <= (y2 >> 4); chunkY++) {
                final int fromY = Math.max(y1, chunkY << 4), toY = Math.min(y2, (chunkY << 4) | 15);
                if (! rules.processChunk(chunkX, chunkY, fromX, toX, fromY, toY, minZ, maxZ)) {
                    for (int x = fromX; x <= toX; x++) {
                        for (int y = fromY; y <= toY; y++) {
                            rules.processColumn(x, y, minZ, maxZ);
                        }
                    }
                }
            }
            if (progressReceiver != null) {
                progressReceiver.setProgress((float) (toX - x1 + 1) / (x2 - x1 + 1) * 0.75f);
            }
        }

        if (flowWater || flowLava) {
            if (progressReceiver != null) {
                progressReceiver.setMessage("Post processing exported blocks (fluids pass)");
            }
            // Pass 2 (water and lava pass). This only schedules updates, which each chunk keeps in the order of its own
            // blocks; visiting the columns chunk by chunk does not change that order either
            if (!NativeFluidFlow.process(minecraftWorld, x1, x2, y1, y2, minZ, maxZ,
                    flowWater, flowLava, progressReceiver)) {
                for (int chunkX = x1 >> 4; chunkX <= (x2 >> 4); chunkX++) {
                    final int fromX = Math.max(x1, chunkX << 4), toX = Math.min(x2, (chunkX << 4) | 15);
                    for (int chunkY = y1 >> 4; chunkY <= (y2 >> 4); chunkY++) {
                        final int fromY = Math.max(y1, chunkY << 4), toY = Math.min(y2, (chunkY << 4) | 15);
                        if (! rules.markFlowingFluids(chunkX, chunkY, fromX, toX, fromY, toY, minZ, maxZ, flowWater, flowLava)) {
                            for (int x = fromX; x <= toX; x++) {
                                for (int y = fromY; y <= toY; y++) {
                                    rules.markFlowingFluids(x, y, minZ, maxZ, flowWater, flowLava);
                                }
                            }
                        }
                    }
                    if (progressReceiver != null) {
                        progressReceiver.setProgress(0.75f + (float) (toX - x1 + 1) / (x2 - x1 + 1) * 0.25f);
                    }
                }
            }
        } else if (progressReceiver != null) {
            progressReceiver.setProgress(1.0f);
        }
    }

    /**
     * The block rules for one post processing run. Most blocks are not subject to any rule, and neither is the block
     * above them; those are recognised from a few flags per material, so that the full rules only run for the others.
     */
    private final class BlockRules {
        BlockRules(MinecraftWorld minecraftWorld, FloatMode sandMode, FloatMode gravelMode, FloatMode cementMode,
                   FloatMode waterMode, FloatMode lavaMode, boolean makeAllLeavesPersistent, boolean leavePlants) {
            this.minecraftWorld = minecraftWorld;
            this.sandMode = sandMode;
            this.gravelMode = gravelMode;
            this.cementMode = cementMode;
            this.waterMode = waterMode;
            this.lavaMode = lavaMode;
            this.makeAllLeavesPersistent = makeAllLeavesPersistent;
            this.leavePlants = leavePlants;
            worldMinZ = minecraftWorld.getMinHeight();
            worldMaxZ = minecraftWorld.getMaxHeight() - 1;
        }

        /** Apply the block rules to one column, from the bottom up. */
        void processColumn(int x, int y, int minZ, int maxZ) {
            Material materialBelow = (minZ <= worldMinZ) ? AIR : minecraftWorld.getMaterialAt(x, y, minZ - 1);
            Material materialAbove = (minZ < worldMinZ) ? AIR : minecraftWorld.getMaterialAt(x, y, minZ);
            int flagsBelow = flags(materialBelow);
            final int columnMaxZ = Math.min(minecraftWorld.getHighestNonAirBlock(x, y), maxZ);
            for (int z = minZ; z <= columnMaxZ; z++) {
                Material material = materialAbove;
                materialAbove = (z < worldMaxZ) ? minecraftWorld.getMaterialAt(x, y, z + 1) : AIR;
                int flags = flags(material);
                if (((flags & SUBJECT) != 0) || ((flagsBelow & SUPPORT) != 0)) {
                    material = apply(x, y, z, material, materialBelow, materialAbove);
                    flags = flags(material);
                }
                materialBelow = material;
                flagsBelow = flags;
            }
        }

        /**
         * Apply the block rules to the columns of a chunk in the 1.18+ format, reading only the blocks a rule may
         * concern. The materials of the chunk are classified by their section palettes first; a block is then only
         * read and passed to the rules if it is {@link #SUBJECT} or the block below it is {@link #SUPPORT}, exactly as
         * {@link #processColumn(int, int, int, int)} decides, where the block below is the one the rules left behind
         * if they changed it. Blocks are only ever changed at or below the block being processed, so the
         * classification made before the first column stays valid for the blocks still to come.
         *
         * @return {@code false} if the chunk cannot be classified this way, in which case nothing was done.
         */
        boolean processChunk(int chunkX, int chunkY, int fromX, int toX, int fromY, int toY, int minZ, int maxZ) {
            final MC118AnvilChunk chunk = classifiableChunk(chunkX, chunkY);
            if (chunk == null) {
                return false;
            }
            final int bottom = Math.max(minZ - 1, worldMinZ);
            final int top = Math.min(maxZ, chunk.getHighestNonAirBlock());
            if (top < minZ) {
                return true;
            }
            final int columnWords = MC118AnvilChunk.columnWords(bottom, top);
            final long[] subjects = new long[256 * columnWords], supports = new long[subjects.length];
            if ((! chunk.markMaterials(bottom, top, material -> (flags(material) & SUBJECT) != 0, subjects))
                    || (! chunk.markMaterials(bottom, top, material -> (flags(material) & SUPPORT) != 0, supports))) {
                return false;
            }
            for (int x = fromX; x <= toX; x++) {
                for (int y = fromY; y <= toY; y++) {
                    final int columnMaxZ = Math.min(minecraftWorld.getHighestNonAirBlock(x, y), maxZ);
                    final int columnBit = ((((y & 15) << 4) | (x & 15)) * columnWords) << 6;
                    // The block below the current one, when the rules have looked at it
                    boolean belowKnown = minZ <= worldMinZ;
                    Material materialBelow = AIR;
                    for (int z = minZ; z <= columnMaxZ; z++) {
                        final boolean candidate = isSet(subjects, columnBit + z - bottom)
                                || (belowKnown ? ((flags(materialBelow) & SUPPORT) != 0)
                                    : isSet(supports, columnBit + z - 1 - bottom));
                        if (! candidate) {
                            // Until the rules look at a block again the block below is not known, so the next block
                            // they look at is the next subject or the next block above a support
                            belowKnown = false;
                            z = nextCandidate(subjects, supports, columnBit, columnWords, z + 1 - bottom) + bottom - 1;
                            continue;
                        }
                        final Material material = minecraftWorld.getMaterialAt(x, y, z);
                        if (! belowKnown) {
                            materialBelow = minecraftWorld.getMaterialAt(x, y, z - 1);
                        }
                        final Material materialAbove = (z < worldMaxZ) ? minecraftWorld.getMaterialAt(x, y, z + 1) : AIR;
                        materialBelow = apply(x, y, z, material, materialBelow, materialAbove);
                        belowKnown = true;
                    }
                }
            }
            return true;
        }

        /**
         * Schedule updates for the uncontained water and lava of the columns of a chunk in the 1.18+ format, reading
         * only blocks of water and lava and the blocks below them, as
         * {@link #markFlowingFluids(int, int, int, int, boolean, boolean)} does for one column.
         *
         * @return {@code false} if the chunk cannot be classified this way, in which case nothing was done.
         */
        boolean markFlowingFluids(int chunkX, int chunkY, int fromX, int toX, int fromY, int toY, int minZ, int maxZ,
                                  boolean flowWater, boolean flowLava) {
            final MC118AnvilChunk chunk = classifiableChunk(chunkX, chunkY);
            if (chunk == null) {
                return false;
            }
            final int fluids = (flowWater ? ANY_WATER : 0) | (flowLava ? LAVA : 0);
            final int bottom = minZ + 1, top = Math.min(maxZ, chunk.getHighestNonAirBlock());
            if (top < bottom) {
                return true;
            }
            final int columnWords = MC118AnvilChunk.columnWords(bottom, top);
            final long[] marked = new long[256 * columnWords];
            if (! chunk.markMaterials(bottom, top, material -> (flags(material) & fluids) != 0, marked)) {
                return false;
            }
            for (int x = fromX; x <= toX; x++) {
                for (int y = fromY; y <= toY; y++) {
                    final int columnMaxZ = Math.min(minecraftWorld.getHighestNonAirBlock(x, y), maxZ);
                    final int columnBit = ((((y & 15) << 4) | (x & 15)) * columnWords) << 6;
                    for (int z = nextMarked(marked, columnBit, columnWords, 0) + bottom; z <= columnMaxZ;
                         z = nextMarked(marked, columnBit, columnWords, z + 1 - bottom) + bottom) {
                        final int flags = flags(minecraftWorld.getMaterialAt(x, y, z)) & fluids;
                        // Water at the lowest level can always flow down into the void
                        final Material materialBelow = ((z == bottom) && (bottom <= worldMinZ)) ? AIR
                                : minecraftWorld.getMaterialAt(x, y, z - 1);
                        if (((flags & ANY_WATER) != 0) && (! isWaterContained(minecraftWorld, x, y, z, materialBelow))) {
                            minecraftWorld.markForUpdateWorld(x, y, z);
                        } else if (((flags & LAVA) != 0) && (! isLavaContained(minecraftWorld, x, y, z, materialBelow))) {
                            minecraftWorld.markForUpdateWorld(x, y, z);
                        }
                    }
                }
            }
            return true;
        }

        /** The chunk at the specified coordinates if its blocks can be classified by section palette. */
        private MC118AnvilChunk classifiableChunk(int chunkX, int chunkY) {
            if (! (minecraftWorld instanceof WorldRegion)) {
                return null;
            }
            final Chunk chunk = minecraftWorld.getChunk(chunkX, chunkY);
            return ((chunk instanceof MC118AnvilChunk) && (chunk.getMinHeight() == worldMinZ)
                    && (chunk.getMaxHeight() == worldMaxZ + 1)) ? (MC118AnvilChunk) chunk : null;
        }

        private boolean isSet(long[] bits, int bit) {
            return (bits[bit >> 6] & (1L << bit)) != 0;
        }

        /**
         * The first marked height at or above {@code from} in the column whose bits start at {@code columnBit}, or a
         * height past the column if there is none.
         */
        private int nextMarked(long[] bits, int columnBit, int columnWords, int from) {
            final int columnWord = columnBit >> 6, limit = columnWords << 6;
            for (int index = from; index < limit; index = (index | 63) + 1) {
                final long word = bits[columnWord + (index >> 6)] & (-1L << index);
                if (word != 0) {
                    return (index & ~63) + Long.numberOfTrailingZeros(word);
                }
            }
            return limit;
        }

        /**
         * The first height at or above {@code from} that is a subject or lies just above a support, in the column whose
         * bits start at {@code columnBit}, or a height past the column if there is none.
         */
        private int nextCandidate(long[] subjects, long[] supports, int columnBit, int columnWords, int from) {
            final int columnWord = columnBit >> 6, limit = columnWords << 6;
            for (int index = from; index < limit; index = (index | 63) + 1) {
                final int word = index >> 6;
                final long belowSupports = (supports[columnWord + word] << 1)
                        | ((word > 0) ? (supports[columnWord + word - 1] >>> 63) : 0L);
                final long candidates = (subjects[columnWord + word] | belowSupports) & (-1L << index);
                if (candidates != 0) {
                    return (index & ~63) + Long.numberOfTrailingZeros(candidates);
                }
            }
            return limit;
        }

        /** Schedule updates for the water and lava in one column that is not contained. */
        void markFlowingFluids(int x, int y, int minZ, int maxZ, boolean flowWater, boolean flowLava) {
            final int fluids = (flowWater ? ANY_WATER : 0) | (flowLava ? LAVA : 0);
            // Water at the lowest level can always flow down into the void, so skip that level
            Material materialBelow = (minZ + 1 <= worldMinZ) ? AIR : minecraftWorld.getMaterialAt(x, y, minZ);
            Material materialAbove = minecraftWorld.getMaterialAt(x, y, minZ + 1);
            final int columnMaxZ = Math.min(minecraftWorld.getHighestNonAirBlock(x, y), maxZ);
            for (int z = minZ + 1; z <= columnMaxZ; z++) {
                final Material material = materialAbove;
                materialAbove = (z < worldMaxZ) ? minecraftWorld.getMaterialAt(x, y, z + 1) : AIR;
                final int flags = flags(material) & fluids;
                if (flags != 0) {
                    if (((flags & ANY_WATER) != 0) && (! isWaterContained(minecraftWorld, x, y, z, materialBelow))) {
                        minecraftWorld.markForUpdateWorld(x, y, z);
                    } else if (((flags & LAVA) != 0) && (! isLavaContained(minecraftWorld, x, y, z, materialBelow))) {
                        minecraftWorld.markForUpdateWorld(x, y, z);
                    }
                }
                materialBelow = material;
            }
        }

        /**
         * Apply the rules to one block.
         *
         * @return The block as it is afterwards.
         */
        private Material apply(int x, int y, int z, Material material, Material materialBelow, Material materialAbove) {
            if (((materialBelow.isNamedOneOf(MC_GRASS_BLOCK, MC_MYCELIUM, MC_FARMLAND, MC_DIRT_PATH, MC_GRASS_PATH)))
                    && (material.containsWater() || (material == ICE) || material.opaque)) {
                // Covered grass, mycelium, tilled earth etc. blocks should be dirt
                minecraftWorld.setMaterialAt(x, y, z - 1, DIRT);
                materialBelow = DIRT;
            } else if (((materialBelow.isNamedOneOf(MC_WARPED_NYLIUM, MC_CRIMSON_NYLIUM)))
                    && (material.opaque)) {
                // Covered nylium should be netherrack
                minecraftWorld.setMaterialAt(x, y, z - 1, NETHERRACK);
                materialBelow = NETHERRACK;
            } else if (makeAllLeavesPersistent && material.leafBlock && (! material.is(PERSISTENT))) {
                material = material.withProperty(PERSISTENT, true);
                minecraftWorld.setMaterialAt(x, y, z, material);
            }
            if (materialBelow.hasPropertySnowy) {
                // The material below has a "snowy" property, so make sure it is set correctly
                if (material.isNamed(MC_SNOW) || material.isNamed(MC_SNOW_BLOCK) || material.isNamedOneOf(MC_POWDER_SNOW)) {
                    // It should be snowy, change it if it isn't
                    if (! materialBelow.is(SNOWY)) {
                        materialBelow = materialBelow.withProperty(SNOWY, true);
                        minecraftWorld.setMaterialAt(x, y, z - 1, materialBelow);
                    }
                } else {
                    // It should NOT be snowy, change it if it is
                    if (materialBelow.is(SNOWY)) {
                        materialBelow = materialBelow.withProperty(SNOWY, false);
                        minecraftWorld.setMaterialAt(x, y, z - 1, materialBelow);
                    }
                }
            }
            // Special case for backwards compatibility: turn legacy upper large flower blocks into modern ones
            if ((material.blockType == BLK_LARGE_FLOWERS) && ((material.data & 0x8) == 0x8) && (materialBelow.blockType == BLK_LARGE_FLOWERS)) {
                material = materialBelow.withProperty(HALF, "upper");
                minecraftWorld.setMaterialAt(x, y, z, material);
            }
            switch (material.name) {
                case MC_SAND:
                case MC_RED_SAND:
                    if (materialBelow.veryInsubstantial) {
                        switch (sandMode) {
                            case DROP:
                                dropBlock(minecraftWorld, x, y, z);
                                material = AIR;
                                break;
                            case SUPPORT:
                                // All unsupported sand should be supported by sandstone
                                minecraftWorld.setMaterialAt(x, y, z, (material == RED_SAND) ? RED_SANDSTONE : SANDSTONE);
                                material = minecraftWorld.getMaterialAt(x, y, z);
                                break;
                            default:
                                // Do nothing
                                break;
                        }
                    }
                    break;
                case MC_GRAVEL:
                    if (materialBelow.veryInsubstantial) {
                        switch (gravelMode) {
                            case DROP:
                                dropBlock(minecraftWorld, x, y, z);
                                material = AIR;
                                break;
                            case SUPPORT:
                                // All unsupported gravel should be supported by stone
                                minecraftWorld.setMaterialAt(x, y, z, STONE);
                                material = STONE;
                                break;
                            default:
                                // Do nothing
                                break;
                        }
                    }
                    break;
                case MC_WHITE_CONCRETE_POWDER:
                case MC_ORANGE_CONCRETE_POWDER:
                case MC_MAGENTA_CONCRETE_POWDER:
                case MC_LIGHT_BLUE_CONCRETE_POWDER:
                case MC_YELLOW_CONCRETE_POWDER:
                case MC_LIME_CONCRETE_POWDER:
                case MC_PINK_CONCRETE_POWDER:
                case MC_GRAY_CONCRETE_POWDER:
                case MC_LIGHT_GRAY_CONCRETE_POWDER:
                case MC_CYAN_CONCRETE_POWDER:
                case MC_PURPLE_CONCRETE_POWDER:
                case MC_BLUE_CONCRETE_POWDER:
                case MC_BROWN_CONCRETE_POWDER:
                case MC_GREEN_CONCRETE_POWDER:
                case MC_RED_CONCRETE_POWDER:
                case MC_BLACK_CONCRETE_POWDER:
                    if (materialBelow.veryInsubstantial) {
                        switch (cementMode) {
                            case DROP:
                                dropBlock(minecraftWorld, x, y, z);
                                material = AIR;
                                break;
                            case SUPPORT:
                                minecraftWorld.setMaterialAt(x, y, z, STONE);
                                material = STONE;
                                break;
                            default:
                                // Do nothing
                                break;
                        }
                    }
                    break;
                case MC_LAVA:
                    if (materialBelow.veryInsubstantial && materialBelow.isNotNamed(MC_LAVA)) {
                        switch (lavaMode) {
                            case DROP:
                                dropFluid(minecraftWorld, x, y, z);
                                break;
                            case SUPPORT:
                                throw new UnsupportedOperationException("Don't know how to support lava yet");
                            default:
                                // Do nothing
                                break;
                        }
                    }
                    break;
                case MC_SNOW:
                    if ((materialBelow == ICE) || materialBelow.isNamed(MC_SNOW) || materialBelow.empty || (materialBelow == PACKED_ICE)) {
                        // Snow can't be on ice, or another snow block, or air (well it could be, but it makes
                        // no sense, would disappear when touched, and it makes this algorithm remove stacks of
                        // snow blocks correctly)
                        material = clearBlock(minecraftWorld, x, y, z);
                    }
                    break;
                case MC_FIRE:
                    // We don't know which blocks are flammable, but at least check whether the fire is not
                    // floating in the air
                    if (materialBelow.empty
                            && materialAbove.empty
                            && minecraftWorld.getMaterialAt(x - 1, y, z).empty
                            && minecraftWorld.getMaterialAt(x + 1, y, z).empty
                            && minecraftWorld.getMaterialAt(x, y - 1, z).empty
                            && minecraftWorld.getMaterialAt(x, y + 1, z).empty) {
                        material = clearBlock(minecraftWorld, x, y, z);
                    }
                    break;
            }
            if (! leavePlants) {
                if (! materialBelow.modded) {
                    switch (material.name) {
                        case MC_DEAD_BUSH:
                            if (materialBelow.isNotNamedOneOf(MC_GRASS_BLOCK, MC_SAND, MC_RED_SAND, MC_DIRT, MC_TERRACOTTA, MC_PODZOL, MC_COARSE_DIRT, MC_ROOTED_DIRT, MC_MOSS_BLOCK, MC_MUD)
                                    && (! materialBelow.name.endsWith("_terracotta"))) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_GRASS:
                        case MC_FERN:
                        case MC_DANDELION:
                        case MC_POPPY:
                        case MC_BLUE_ORCHID:
                        case MC_ALLIUM:
                        case MC_AZURE_BLUET:
                        case MC_RED_TULIP:
                        case MC_ORANGE_TULIP:
                        case MC_WHITE_TULIP:
                        case MC_PINK_TULIP:
                        case MC_OXEYE_DAISY:
                        case MC_CORNFLOWER:
                        case MC_LILY_OF_THE_VALLEY:
                        case MC_WITHER_ROSE:
                        case MC_SWEET_BERRY_BUSH:
                            if (materialBelow.isNotNamedOneOf(MC_GRASS_BLOCK, MC_DIRT, MC_COARSE_DIRT, MC_PODZOL, MC_FARMLAND, MC_ROOTED_DIRT, MC_MOSS_BLOCK, MC_MUD)) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_RED_MUSHROOM:
                        case MC_BROWN_MUSHROOM:
                            if (materialBelow.isNotNamedOneOf(MC_GRASS_BLOCK, MC_DIRT, MC_PODZOL, MC_COARSE_DIRT, MC_MYCELIUM, MC_STONE, MC_GRANITE, MC_DIORITE, MC_ANDESITE)) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_WHEAT:
                            if (materialBelow.isNotNamed(MC_FARMLAND)) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_SUNFLOWER:
                        case MC_LILAC:
                        case MC_TALL_GRASS:
                        case MC_LARGE_FERN:
                        case MC_ROSE_BUSH:
                        case MC_PEONY:
                            if ("lower".equals(material.getProperty(HALF))) {
                                // Lower half of double high plant; check there's grass or dirt below
                                if (materialBelow.isNotNamedOneOf(MC_GRASS_BLOCK, MC_DIRT, MC_COARSE_DIRT, MC_PODZOL, MC_FARMLAND, MC_ROOTED_DIRT, MC_MOSS_BLOCK, MC_MUD)) {
                                    // Double high plants can (presumably) only exist on grass or dirt // TODO: check
                                    // The upper block will be removed below in the next iteration
                                    material = clearBlock(minecraftWorld, x, y, z);
                                }
                            }
                            break;
                        case MC_CACTUS:
                            if ((materialBelow != SAND) && (materialBelow != RED_SAND) && materialBelow.isNotNamed(MC_CACTUS)) {
                                // Cactus blocks can only be on top of sand or other cactus blocks
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_SUGAR_CANE:
                            if (materialBelow.isNotNamedOneOf(MC_GRASS_BLOCK, MC_DIRT, MC_PODZOL, MC_COARSE_DIRT, MC_ROOTED_DIRT, MC_MOSS_BLOCK, MC_MUD, MC_SAND, MC_RED_SAND, MC_SUGAR_CANE)) {
                                // Sugar cane blocks can only be on top of grass, dirt, sand or other sugar cane
                                // blocks
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_NETHER_WART:
                            if (materialBelow != SOUL_SAND) {
                                // Nether wart blocks can only be on top of soul sand
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_CHORUS_FLOWER:
                        case MC_CHORUS_PLANT:
                            if ((materialBelow != END_STONE) && materialBelow.isNotNamed(MC_CHORUS_PLANT)) {
                                // Chorus flower and plant blocks can only be on top of end stone or other chorus
                                // plant blocks
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_KELP:
                        case MC_KELP_PLANT:
                        case MC_TALL_SEAGRASS:
                            if (! ((materialBelow.solid && materialBelow.opaque && materialBelow.natural) || materialBelow.isNamedOneOf(MC_KELP, MC_KELP_PLANT, MC_TALL_SEAGRASS))) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_SEAGRASS:
                        case MC_SEA_PICKLE:
                        case MC_TUBE_CORAL:
                        case MC_BRAIN_CORAL:
                        case MC_BUBBLE_CORAL:
                        case MC_FIRE_CORAL:
                        case MC_HORN_CORAL:
                        case MC_DEAD_TUBE_CORAL:
                        case MC_DEAD_BRAIN_CORAL:
                        case MC_DEAD_BUBBLE_CORAL:
                        case MC_DEAD_FIRE_CORAL:
                        case MC_DEAD_HORN_CORAL:
                        case MC_TUBE_CORAL_FAN:
                        case MC_BRAIN_CORAL_FAN:
                        case MC_BUBBLE_CORAL_FAN:
                        case MC_FIRE_CORAL_FAN:
                        case MC_HORN_CORAL_FAN:
                        case MC_DEAD_TUBE_CORAL_FAN:
                        case MC_DEAD_BRAIN_CORAL_FAN:
                        case MC_DEAD_BUBBLE_CORAL_FAN:
                        case MC_DEAD_FIRE_CORAL_FAN:
                        case MC_DEAD_HORN_CORAL_FAN:
                            if (! (materialBelow.solid && materialBelow.opaque && materialBelow.natural)) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                        case MC_LILY_PAD:
                            if (! materialBelow.containsWater()) {
                                material = clearBlock(minecraftWorld, x, y, z);
                            }
                            break;
                    }
                }
                if (material.vegetation && material.isPropertySet(MC_HALF)) {
                    // Check that all lower and upper halves of plants have their corresponding opposite half
                    if ("upper".equals(material.getProperty(HALF))) {
                        if (materialBelow.isNotNamedSameAs(material) || (! materialBelow.isPropertySet(MC_HALF)) || (! "lower".equals(materialBelow.getProperty(HALF)))) {
                            material = clearBlock(minecraftWorld, x, y, z);
                        }
                    } else {
                        if ((materialAbove.isNotNamedSameAs(material) || (! materialAbove.isPropertySet(MC_HALF)) || (! "upper".equals(materialAbove.getProperty(HALF))))
                                && (! (material.isNamed(MC_PITCHER_CROP) && material.getProperty(AGE) < 3))) { // pitcher_crop aged 0-2 has no upper block above it
                            material = clearBlock(minecraftWorld, x, y, z);
                        }
                    }
                }
            }
            if (material.containsWater() && materialBelow.veryInsubstantial && (! materialBelow.containsWater())) {
                switch (waterMode) {
                    case DROP:
                        dropFluid(minecraftWorld, x, y, z);
                        break;
                    case SUPPORT:
                        throw new UnsupportedOperationException("Don't know how to support water yet");
                    default:
                        // Do nothing
                        break;
                }
            }
            return material;
        }

        private int flags(Material material) {
            // A column is mostly made of a handful of materials, which the last few looked up catch without hashing
            for (int i = 0; i < RECENT; i++) {
                if (recentMaterials[i] == material) {
                    return recentFlags[i];
                }
            }
            Integer flags = knownFlags.get(material);
            if (flags == null) {
                flags = classify(material);
                knownFlags.put(material, flags);
            }
            recentMaterials[nextRecent] = material;
            recentFlags[nextRecent] = flags;
            nextRecent = (nextRecent + 1) % RECENT;
            return flags;
        }

        private final MinecraftWorld minecraftWorld;
        private final FloatMode sandMode, gravelMode, cementMode, waterMode, lavaMode;
        private final boolean makeAllLeavesPersistent, leavePlants;
        private final int worldMinZ, worldMaxZ;
        private final Map<Material, Integer> knownFlags = new IdentityHashMap<>();
        private final Material[] recentMaterials = new Material[RECENT];
        private final int[] recentFlags = new int[RECENT];
        private int nextRecent;
    }

    /**
     * Which rules could apply to a material. This may claim more than applies, but never less: a block that is not
     * {@link #SUBJECT} on a block that is not {@link #SUPPORT} must be left exactly as it is by the rules.
     */
    private int classify(Material material) {
        int flags = 0;
        if (material.leafBlock || (material.blockType == BLK_LARGE_FLOWERS) || SUBJECT_NAMES.contains(material.name)
                || (material.vegetation && material.isPropertySet(MC_HALF)) || material.containsWater()) {
            flags |= SUBJECT;
        }
        if (material.hasPropertySnowy || SUPPORT_NAMES.contains(material.name)) {
            flags |= SUPPORT;
        }
        if (containsAnyWater(material)) {
            flags |= ANY_WATER;
        }
        if (material.isNamed(MC_LAVA)) {
            flags |= LAVA;
        }
        return flags;
    }

    private static Material clearBlock(MinecraftWorld minecraftWorld, int x, int y, int z) {
        if (minecraftWorld.getMaterialAt(x, y, z).containsWater()) {
            minecraftWorld.setMaterialAt(x, y, z, STATIONARY_WATER);
            return STATIONARY_WATER;
        } else {
            minecraftWorld.setMaterialAt(x, y, z, AIR);
            return AIR;
        }
    }

    /** The block itself may be changed by a rule. */
    private static final int SUBJECT = 1;
    /** The block above may be changed, or this block changed, by a rule because of what this block is. */
    private static final int SUPPORT = 2;
    private static final int ANY_WATER = 4;
    private static final int LAVA = 8;
    /** How many recently classified materials the rules remember. */
    private static final int RECENT = 8;

    /** The names the rules for individual blocks look for. */
    private static final Set<String> SUBJECT_NAMES = ImmutableSet.of(
            // Gravity, snow and fire
            MC_SAND, MC_RED_SAND, MC_GRAVEL, MC_WHITE_CONCRETE_POWDER, MC_ORANGE_CONCRETE_POWDER,
            MC_MAGENTA_CONCRETE_POWDER, MC_LIGHT_BLUE_CONCRETE_POWDER, MC_YELLOW_CONCRETE_POWDER,
            MC_LIME_CONCRETE_POWDER, MC_PINK_CONCRETE_POWDER, MC_GRAY_CONCRETE_POWDER, MC_LIGHT_GRAY_CONCRETE_POWDER,
            MC_CYAN_CONCRETE_POWDER, MC_PURPLE_CONCRETE_POWDER, MC_BLUE_CONCRETE_POWDER, MC_BROWN_CONCRETE_POWDER,
            MC_GREEN_CONCRETE_POWDER, MC_RED_CONCRETE_POWDER, MC_BLACK_CONCRETE_POWDER, MC_LAVA, MC_SNOW, MC_FIRE,
            // Plants
            MC_DEAD_BUSH, MC_GRASS, MC_FERN, MC_DANDELION, MC_POPPY, MC_BLUE_ORCHID, MC_ALLIUM, MC_AZURE_BLUET,
            MC_RED_TULIP, MC_ORANGE_TULIP, MC_WHITE_TULIP, MC_PINK_TULIP, MC_OXEYE_DAISY, MC_CORNFLOWER,
            MC_LILY_OF_THE_VALLEY, MC_WITHER_ROSE, MC_SWEET_BERRY_BUSH, MC_RED_MUSHROOM, MC_BROWN_MUSHROOM, MC_WHEAT,
            MC_SUNFLOWER, MC_LILAC, MC_TALL_GRASS, MC_LARGE_FERN, MC_ROSE_BUSH, MC_PEONY, MC_CACTUS, MC_SUGAR_CANE,
            MC_NETHER_WART, MC_CHORUS_FLOWER, MC_CHORUS_PLANT, MC_KELP, MC_KELP_PLANT, MC_TALL_SEAGRASS, MC_SEAGRASS,
            MC_SEA_PICKLE, MC_TUBE_CORAL, MC_BRAIN_CORAL, MC_BUBBLE_CORAL, MC_FIRE_CORAL, MC_HORN_CORAL,
            MC_DEAD_TUBE_CORAL, MC_DEAD_BRAIN_CORAL, MC_DEAD_BUBBLE_CORAL, MC_DEAD_FIRE_CORAL, MC_DEAD_HORN_CORAL,
            MC_TUBE_CORAL_FAN, MC_BRAIN_CORAL_FAN, MC_BUBBLE_CORAL_FAN, MC_FIRE_CORAL_FAN, MC_HORN_CORAL_FAN,
            MC_DEAD_TUBE_CORAL_FAN, MC_DEAD_BRAIN_CORAL_FAN, MC_DEAD_BUBBLE_CORAL_FAN, MC_DEAD_FIRE_CORAL_FAN,
            MC_DEAD_HORN_CORAL_FAN, MC_LILY_PAD);

    /** The names of the blocks that are changed when covered. */
    private static final Set<String> SUPPORT_NAMES = ImmutableSet.of(MC_GRASS_BLOCK, MC_MYCELIUM, MC_FARMLAND,
            MC_DIRT_PATH, MC_GRASS_PATH, MC_WARPED_NYLIUM, MC_CRIMSON_NYLIUM);
}
