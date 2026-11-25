package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;

import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.pepsoft.worldpainter.biomeschemes.Minecraft1_17Biomes.BIOME_PLAINS;

/**
 * Checks that the materials of a mixed material in blobs mode decided natively a column at a time are those it returns
 * block by block, for rows of different occurrences and scales.
 */
public class BlobMaterialColumnParityTest {
    @Test
    public void nativeColumnsMatchTheMixedMaterial() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final MixedMaterial[] mixedMaterials = {
                blobs(1.0f, new MixedMaterial.Row(Material.STONE, 700, 1.0f), new MixedMaterial.Row(Material.GRANITE, 200, 1.0f),
                        new MixedMaterial.Row(Material.DIORITE, 100, 1.0f)),
                blobs(2.5f, new MixedMaterial.Row(Material.DIRT, 500, 0.5f), new MixedMaterial.Row(Material.GRAVEL, 250, 3.0f),
                        new MixedMaterial.Row(Material.COBBLESTONE, 150, 1.0f), new MixedMaterial.Row(Material.CLAY, 100, 0.37f)),
                blobs(0.8f, new MixedMaterial.Row(Material.SAND, 10, 1.0f), new MixedMaterial.Row(Material.SANDSTONE, 990, 1.7f))};
        final Random random = new Random(20261125L);
        final byte[] indices = new byte[512];
        for (MixedMaterial mixedMaterial: mixedMaterials) {
            for (long seed: new long[] {0L, 77L, -9_999_999_999L}) {
                for (int column = 0; column < 30; column++) {
                    final int x = random.nextInt(200_000) - 100_000, y = random.nextInt(200_000) - 100_000;
                    final int zFrom = -64 - random.nextInt(10), zTo = zFrom + random.nextInt(400);
                    final List<Material> materials = mixedMaterial.getMaterialColumn(seed, x, y, zFrom, zTo, indices);
                    assertNotNull(materials);
                    for (int z = zFrom; z <= zTo; z++) {
                        assertSame(mixedMaterial.getName() + " seed " + seed + " at " + x + "," + y + "," + z,
                                mixedMaterial.getMaterial(seed, x, y, z), materials.get(indices[z - zFrom]));
                    }
                }
            }
        }
    }

    @Test
    public void otherModesAreLeftToJava() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final MixedMaterial noise = new MixedMaterial("Noise", new MixedMaterial.Row[] {new MixedMaterial.Row(Material.STONE, 500, 1.0f),
                new MixedMaterial.Row(Material.DIRT, 500, 1.0f)}, BIOME_PLAINS, MixedMaterial.Mode.NOISE,
                1.0f, null, null, 0, 0, false);
        assertNull(noise.getMaterialColumn(0L, 0, 0, 0, 10, new byte[11]));
    }

    private static MixedMaterial blobs(float scale, MixedMaterial.Row... rows) {
        return new MixedMaterial("Blobs " + rows.length, rows, BIOME_PLAINS, MixedMaterial.Mode.BLOBS, scale,
                null, null, 0, 0, false);
    }
}
