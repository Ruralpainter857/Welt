package org.pepsoft.minecraft;

import org.junit.Test;
import org.pepsoft.util.PackedArrayCube;

import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertSame;
import static org.pepsoft.minecraft.Material.*;

/**
 * Filling a run of a column at once leaves chunks and cubes exactly as setting each block of the run would, across
 * absent, uniform and mixed sections, air included.
 */
public class ColumnFillTest {
    @Test
    public void chunkRunsMatchSettingEachBlock() {
        final Material[] materials = {STONE, DIRT, AIR, GRAVEL, WATER, STONE, AIR, SAND};
        final Random random = new Random(20261125);
        for (int round = 0; round < 40; round++) {
            final MC118AnvilChunk blockByBlock = new MC118AnvilChunk(0, 0, -64, 320);
            final MC118AnvilChunk byRun = new MC118AnvilChunk(0, 0, -64, 320);
            // Some sections start out uniform
            for (int y = -64; y < 0; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        if ((round & 1) == 0) {
                            blockByBlock.setMaterial(x, y, z, DEEPSLATE_Y);
                            byRun.setMaterial(x, y, z, DEEPSLATE_Y);
                        }
                    }
                }
            }
            for (int runs = 0; runs < 200; runs++) {
                final int x = random.nextInt(16), z = random.nextInt(16);
                final int fromY = -64 + random.nextInt(384), toY = Math.min(319, fromY + random.nextInt(80) - 10);
                final Material material = materials[random.nextInt(materials.length)];
                for (int y = fromY; y <= toY; y++) {
                    blockByBlock.setMaterial(x, y, z, material);
                }
                byRun.setMaterials(x, fromY, toY, z, material);
            }
            for (int y = -64; y < 320; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        assertSame("round " + round + " at " + x + "," + y + "," + z, blockByBlock.getMaterial(x, y, z),
                                byRun.getMaterial(x, y, z));
                    }
                }
            }
        }
    }

    @Test
    public void cubeRunsMatchSettingEachValue() {
        final String previous = System.getProperty("welt.packedArrayCube.compactPaletteStorage");
        try {
            for (String storage: new String[] {"false", "true"}) {
                System.setProperty("welt.packedArrayCube.compactPaletteStorage", storage);
                final Random random = new Random(7);
                // Up to 300 distinct values, so that compact cubes also switch to one reference per value
                for (int distinct: new int[] {3, 40, 300}) {
                    final PackedArrayCube<String> eachValue = new PackedArrayCube<>(16, 4, false, String.class);
                    final PackedArrayCube<String> byRun = new PackedArrayCube<>(16, 4, false, String.class);
                    for (int runs = 0; runs < 2000; runs++) {
                        final int x = random.nextInt(16), y = random.nextInt(16);
                        final int fromZ = random.nextInt(16), toZ = Math.min(15, fromZ + random.nextInt(8));
                        final String value = "value-" + random.nextInt(distinct);
                        for (int z = fromZ; z <= toZ; z++) {
                            eachValue.setValue(x, y, z, value);
                        }
                        byRun.setValues(x, y, fromZ, toZ, value);
                    }
                    final String[] expected = new String[4096], actual = new String[4096];
                    eachValue.copyValuesTo(expected, 0);
                    byRun.copyValuesTo(actual, 0);
                    assertArrayEquals("storage " + storage + ", " + distinct + " values", expected, actual);
                }
            }
        } finally {
            if (previous == null) {
                System.clearProperty("welt.packedArrayCube.compactPaletteStorage");
            } else {
                System.setProperty("welt.packedArrayCube.compactPaletteStorage", previous);
            }
        }
    }
}
