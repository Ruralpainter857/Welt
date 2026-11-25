package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.minecraft.Material;
import org.pepsoft.util.PerlinNoise;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Checks that the materials of the terrains that can be decided a column at a time (see
 * {@link Terrain#getSubsurfaceColumn}) are those the terrains return block by block, including the fade of the stone
 * mix to tuff and deepslate below zero.
 */
public class SubsurfaceColumnParityTest {
    @Test
    @SuppressWarnings("deprecation") // Terrain.SNOW, still found in old worlds
    public void nativeColumnsMatchTheTerrains() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final Random random = new Random(20261125L);
        final byte[] indices = new byte[512];
        for (Terrain terrain: new Terrain[] {Terrain.STONE_MIX, Terrain.ROCK, Terrain.SNOW, Terrain.NETHERLIKE, Terrain.MESA,
                Terrain.RESOURCES}) {
            for (long seed: new long[] {0L, 1L, 8_675_309L, -4_242_424_242L, Long.MAX_VALUE - 3}) {
                for (int column = 0; column < 40; column++) {
                    final int x = (column < 10) ? column - 5 : random.nextInt(2_000_000) - 1_000_000;
                    final int y = (column < 10) ? 3 - column : random.nextInt(2_000_000) - 1_000_000;
                    final int zFrom = -64 - random.nextInt(10), zTo = zFrom + 100 + random.nextInt(380);
                    final List<Material> materials = terrain.getSubsurfaceColumn(seed, x, y, zFrom, zTo, indices);
                    assertNotNull(terrain + " is decided a column at a time", materials);
                    for (int z = zFrom; z <= zTo; z++) {
                        assertSame(terrain + " seed " + seed + " at " + x + "," + y + "," + z,
                                terrain.getMaterial(null, seed, x, y, z, zTo), materials.get(indices[z - zFrom]));
                    }
                }
            }
        }
    }

    @Test
    public void otherTerrainsAndUnusableColumnsAreLeftToJava() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final byte[] indices = new byte[4];
        assertNull(Terrain.GRASS.getSubsurfaceColumn(0L, 0, 0, 0, 3, indices));
        assertNull(Terrain.BEACHES.getSubsurfaceColumn(0L, 0, 0, 0, 3, indices));
        assertNull(Terrain.STONE_MIX.getSubsurfaceColumn(0L, 0, 0, 0, 4, indices));
        assertNull(Terrain.ROCK.getSubsurfaceColumn(0L, 0, 0, 5, 4, indices));
        assertArrayEquals(new byte[4], indices);
    }

    @Test
    public void levelsAreExceededExactlyAtTheirThresholds() {
        for (double level: new double[] {0, .4, -.25, 0.1f, PerlinNoise.getLevelForPromillage(45)}) {
            final float threshold = FirstMatchColumn.above(level);
            assertTrue(threshold > level);
            assertFalse(Math.nextDown(threshold) > level);
        }
    }
}
