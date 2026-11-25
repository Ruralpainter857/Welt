package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Checks that the materials of the Stone Mix terrain decided natively a column at a time are those the terrain returns
 * block by block, including the fade to tuff and deepslate below zero.
 */
public class StoneMixColumnParityTest {
    @Test
    public void nativeColumnsMatchTheTerrain() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final Random random = new Random(20261125L);
        final byte[] materials = new byte[512];
        for (long seed: new long[] {0L, 1L, 8_675_309L, -4_242_424_242L, Long.MAX_VALUE - 3}) {
            for (int column = 0; column < 60; column++) {
                final int x = (column < 10) ? column - 5 : random.nextInt(2_000_000) - 1_000_000;
                final int y = (column < 10) ? 3 - column : random.nextInt(2_000_000) - 1_000_000;
                final int zFrom = -64 - random.nextInt(10), zTo = zFrom + 100 + random.nextInt(380);
                assertTrue(Terrain.stoneMixColumn(seed, x, y, zFrom, zTo, materials));
                for (int z = zFrom; z <= zTo; z++) {
                    final Material expected = Terrain.STONE_MIX.getMaterial(null, seed, x, y, z, zTo);
                    assertSame("seed " + seed + " at " + x + "," + y + "," + z, expected,
                            Terrain.STONE_MIX_MATERIALS.get(materials[z - zFrom]));
                }
            }
        }
    }

    @Test
    public void unusableColumnsAreLeftToJava() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final byte[] materials = new byte[4];
        assertFalse(Terrain.stoneMixColumn(0L, 0, 0, 0, 4, materials));
        assertFalse(Terrain.stoneMixColumn(0L, 0, 0, 5, 4, materials));
        assertArrayEquals(new byte[4], materials);
    }
}
