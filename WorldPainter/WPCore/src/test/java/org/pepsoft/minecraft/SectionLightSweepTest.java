package org.pepsoft.minecraft;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pepsoft.util.Box;
import org.pepsoft.worldpainter.DefaultPlugin;
import org.pepsoft.worldpainter.exporting.BlockPropertiesCalculator;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;
import org.pepsoft.worldpainter.platforms.JavaExportSettings;

import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.pepsoft.minecraft.Constants.*;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.platforms.JavaExportSettings.FloatMode.LEAVE_FLOATING;

/**
 * The native sweep of the second light pass must leave a group of 1.18 chunks exactly as the Java sweep does, through
 * the whole light calculation: the same light values, sections and light arrays, the same highest sections with sky
 * light and the same materials, including the leaf distances. Some of the dirty areas do not follow chunk boundaries,
 * as those of objects do not.
 */
public class SectionLightSweepTest {
    private String previous;

    @Before
    public void remember() {
        previous = System.getProperty(NativeFeatures.LIGHT_SWEEP);
    }

    @After
    public void restore() {
        if (previous == null) {
            System.clearProperty(NativeFeatures.LIGHT_SWEEP);
        } else {
            System.setProperty(NativeFeatures.LIGHT_SWEEP, previous);
        }
    }

    @Test
    public void nativeSweepLeavesTheChunksAsTheJavaSweepDoes() {
        System.clearProperty(NativeFeatures.LIGHT_SWEEP);
        assumeTrue("welt_slices is only built by the native Maven profile", NativeSlices.isLightSweepAvailable());
        for (int seed = 0; seed < 40; seed++) {
            final boolean skyLight = (seed % 4) != 1, blockLight = (seed % 4) != 2, leafDistance = (seed % 3) != 0;
            final boolean removeFloatingLeaves = leafDistance && ((seed % 5) == 0);
            final ChunkGrid expected = new ChunkGrid(seed), actual = new ChunkGrid(seed);
            final int[] area = ((seed % 2) == 0) ? new int[] {0, 48, 0, 48} : new int[] {3 + seed % 7, 45 - seed % 5, 9, 40};
            calculate(expected, false, skyLight, blockLight, leafDistance, removeFloatingLeaves, area);
            final long before = SectionLightSweep.completedSweeps();
            calculate(actual, true, skyLight, blockLight, leafDistance, removeFloatingLeaves, area);
            if (skyLight || blockLight || leafDistance) {
                assertTrue("seed " + seed + " took the Java sweep", SectionLightSweep.completedSweeps() > before);
            }
            for (int i = 0; i < 9; i++) {
                assertSameChunk("seed " + seed + " chunk " + i, expected.chunks[i], actual.chunks[i]);
            }
        }
    }

    private static void calculate(ChunkGrid world, boolean nativeSweep, boolean skyLight, boolean blockLight,
                                  boolean leafDistance, boolean removeFloatingLeaves, int[] area) {
        System.setProperty(NativeFeatures.LIGHT_SWEEP, Boolean.toString(nativeSweep));
        final JavaExportSettings settings = new JavaExportSettings(LEAVE_FLOATING, LEAVE_FLOATING, LEAVE_FLOATING,
                LEAVE_FLOATING, LEAVE_FLOATING, false, false, skyLight, blockLight, leafDistance, removeFloatingLeaves,
                false, false);
        final BlockPropertiesCalculator calculator = new BlockPropertiesCalculator(world, DefaultPlugin.JAVA_ANVIL_1_18,
                null, settings);
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (MC118AnvilChunk chunk: world.chunks) {
            final int[] marks = calculator.firstPass(chunk);
            low = Math.min(low, marks[0]);
            high = Math.max(high, marks[1]);
        }
        if (low != Integer.MAX_VALUE) {
            calculator.setDirtyArea(new Box(area[0], area[1], low, high + 1, area[2], area[3]));
            while (calculator.secondPass()) {
                // Keep going until nothing changes
            }
            calculator.finalise();
        }
    }

    private static void assertSameChunk(String context, MC118AnvilChunk expected, MC118AnvilChunk actual) {
        assertEquals(context, expected.highestSectionWithSkylight, actual.highestSectionWithSkylight);
        for (int index = 0; index < expected.sections.length; index++) {
            final MC118AnvilChunk.Section left = expected.sections[index], right = actual.sections[index];
            assertEquals(context + " section " + index, left == null, right == null);
            if (left != null) {
                assertArrayEquals(context + " sky " + index, left.skyLight, right.skyLight);
                assertArrayEquals(context + " block " + index, left.blockLight, right.blockLight);
            }
        }
        for (int y = -64; y < 320; y++) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    assertSame(context + " at " + x + "," + y + "," + z, expected.getMaterial(x, y, z), actual.getMaterial(x, y, z));
                }
            }
        }
    }

    /** Three by three chunks of terrain with trees, water, glass, light sources and some explicit light arrays. */
    static final class ChunkGrid implements MinecraftWorld {
        ChunkGrid(int seed) {
            final Random random = new Random(seed);
            final Material log = Material.get(MC_OAK_LOG), leaves = Material.get(MC_OAK_LEAVES);
            final Material[] scattered = {GLASS, WATER, TORCH, GLOWSTONE, leaves.withProperty(MC_DISTANCE, "7"),
                    leaves, log, Material.get(MC_OAK_SLAB), STATIONARY_WATER};
            final int terrain = -40 + random.nextInt(120);
            for (int i = 0; i < 9; i++) {
                final MC118AnvilChunk chunk = new MC118AnvilChunk(i % 3, i / 3, -64, 320);
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        final int top = terrain + random.nextInt(4);
                        for (int y = -64; y <= top; y++) {
                            chunk.setMaterial(x, y, z, (random.nextInt(60) == 0) ? scattered[random.nextInt(scattered.length)] : STONE);
                        }
                        for (int y = top + 1; y <= top + 3; y++) {
                            if (random.nextInt(3) == 0) {
                                chunk.setMaterial(x, y, z, WATER);
                            }
                        }
                        // A tree now and then, with leaves around the top of the trunk
                        if (random.nextInt(40) == 0) {
                            final int height = 3 + random.nextInt(4);
                            for (int y = top + 1; y <= top + height; y++) {
                                chunk.setMaterial(x, y, z, log);
                            }
                            for (int dx = -2; dx <= 2; dx++) {
                                for (int dz = -2; dz <= 2; dz++) {
                                    for (int dy = 0; dy <= 2; dy++) {
                                        final int lx = x + dx, lz = z + dz, ly = top + height - 1 + dy;
                                        if ((lx >= 0) && (lx < 16) && (lz >= 0) && (lz < 16)
                                                && (chunk.getMaterial(lx, ly, lz) == AIR)) {
                                            chunk.setMaterial(lx, ly, lz, random.nextBoolean() ? leaves
                                                    : leaves.withProperty(MC_DISTANCE, Integer.toString(1 + random.nextInt(7))));
                                        }
                                    }
                                }
                            }
                        }
                        // Floating leaves and light sources in the air
                        if (random.nextInt(50) == 0) {
                            chunk.setMaterial(x, top + 10 + random.nextInt(20), z, random.nextBoolean() ? leaves : TORCH);
                        }
                    }
                }
                if (random.nextInt(3) == 0) {
                    for (int n = 0; n < 300; n++) {
                        final int x = random.nextInt(16), y = -64 + random.nextInt(384), z = random.nextInt(16);
                        chunk.setSkyLightLevel(x, y, z, random.nextInt(16));
                        chunk.setBlockLightLevel(x, y, z, random.nextInt(16));
                    }
                }
                chunks[i] = chunk;
            }
        }

        private MC118AnvilChunk chunkAt(int x, int z) {
            return ((x >= 0) && (x < 48) && (z >= 0) && (z < 48)) ? chunks[(x >> 4) + (z >> 4) * 3] : null;
        }

        @Override
        public Chunk getChunk(int x, int z) {
            return ((x >= 0) && (x < 3) && (z >= 0) && (z < 3)) ? chunks[x + z * 3] : null;
        }

        @Override
        public Chunk getChunkForEditing(int x, int z) {
            return getChunk(x, z);
        }

        @Override
        public boolean isChunkPresent(int x, int z) {
            return getChunk(x, z) != null;
        }

        @Override
        public Material getMaterialAt(int x, int y, int height) {
            final MC118AnvilChunk chunk = chunkAt(x, y);
            return ((chunk == null) || (height >= 320)) ? AIR : chunk.getMaterial(x & 15, height, y & 15);
        }

        @Override
        public void setMaterialAt(int x, int y, int height, Material material) {
            final MC118AnvilChunk chunk = chunkAt(x, y);
            if ((chunk != null) && (height < 320)) {
                chunk.setMaterial(x & 15, height, y & 15, material);
            }
        }

        @Override
        public int getSkyLightLevel(int x, int y, int height) {
            if (height >= 320) {
                return 15;
            }
            final MC118AnvilChunk chunk = chunkAt(x, y);
            return (chunk == null) ? 0 : chunk.getSkyLightLevel(x & 15, height, y & 15);
        }

        @Override
        public void setSkyLightLevel(int x, int y, int height, int skyLightLevel) {
            final MC118AnvilChunk chunk = chunkAt(x, y);
            if ((chunk != null) && (height < 320)) {
                chunk.setSkyLightLevel(x & 15, height, y & 15, skyLightLevel);
            }
        }

        @Override
        public int getBlockLightLevel(int x, int y, int height) {
            final MC118AnvilChunk chunk = chunkAt(x, y);
            return ((chunk == null) || (height >= 320)) ? 0 : chunk.getBlockLightLevel(x & 15, height, y & 15);
        }

        @Override
        public void setBlockLightLevel(int x, int y, int height, int blockLightLevel) {
            final MC118AnvilChunk chunk = chunkAt(x, y);
            if ((chunk != null) && (height < 320)) {
                chunk.setBlockLightLevel(x & 15, height, y & 15, blockLightLevel);
            }
        }

        @Override
        public int getHighestNonAirBlock(int x, int y) {
            final MC118AnvilChunk chunk = chunkAt(x, y);
            return (chunk == null) ? Integer.MIN_VALUE : chunk.getHighestNonAirBlock(x & 15, y & 15);
        }

        @Override public int getMinHeight() { return -64; }
        @Override public int getMaxHeight() { return 320; }
        @Override public int getBlockTypeAt(int x, int y, int height) { throw new UnsupportedOperationException(); }
        @Override public int getDataAt(int x, int y, int height) { throw new UnsupportedOperationException(); }
        @Override public void setBlockTypeAt(int x, int y, int height, int blockType) { throw new UnsupportedOperationException(); }
        @Override public void setDataAt(int x, int y, int height, int data) { throw new UnsupportedOperationException(); }
        @Override public void addEntity(double x, double y, double height, Entity entity) { throw new UnsupportedOperationException(); }
        @Override public void addTileEntity(int x, int y, int height, TileEntity tileEntity) { throw new UnsupportedOperationException(); }
        @Override public void addChunk(Chunk chunk) { throw new UnsupportedOperationException(); }
        @Override public void close() {}

        final MC118AnvilChunk[] chunks = new MC118AnvilChunk[9];
    }
}
