package org.pepsoft.minecraft;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pepsoft.worldpainter.DefaultPlugin;
import org.pepsoft.worldpainter.exporting.BlockPropertiesCalculator;
import org.pepsoft.worldpainter.nativeapi.NativeFeatures;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;
import org.pepsoft.worldpainter.platforms.JavaExportSettings;

import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.pepsoft.minecraft.Constants.MC_DISTANCE;
import static org.pepsoft.minecraft.Constants.MC_OAK_LEAVES;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.platforms.JavaExportSettings.FloatMode.LEAVE_FLOATING;

/**
 * The native first light pass must leave a 1.18 chunk exactly as the Java pass does: the same light values, the same
 * sections and light arrays, the same highest section with sky light and the same marks.
 */
public class SectionLightPassTest {
    private String previous;

    @Before
    public void remember() {
        previous = System.getProperty(NativeFeatures.LIGHT_PASS);
    }

    @After
    public void restore() {
        if (previous == null) {
            System.clearProperty(NativeFeatures.LIGHT_PASS);
        } else {
            System.setProperty(NativeFeatures.LIGHT_PASS, previous);
        }
    }

    @Test
    public void nativePassLeavesTheChunkAsTheJavaPassDoes() {
        System.clearProperty(NativeFeatures.LIGHT_PASS);
        assumeTrue("welt_slices is only built by the native Maven profile", NativeSlices.isLightPassAvailable());
        for (int seed = 0; seed < 120; seed++) {
            final boolean skyLight = (seed % 4) != 1, blockLight = (seed % 4) != 2, leafDistance = (seed % 3) != 0;
            if (! (skyLight || blockLight || leafDistance)) {
                continue;
            }
            final MC118AnvilChunk expected = chunk(seed), actual = chunk(seed);
            final int[] expectedMarks = firstPass(expected, false, skyLight, blockLight, leafDistance);
            final long before = SectionLightPass.completedPasses();
            final int[] actualMarks = firstPass(actual, true, skyLight, blockLight, leafDistance);
            assertEquals("seed " + seed + " took the Java pass", before + 1, SectionLightPass.completedPasses());
            final String context = "seed " + seed;
            assertArrayEquals(context, expectedMarks, actualMarks);
            assertEquals(context, expected.highestSectionWithSkylight, actual.highestSectionWithSkylight);
            for (int index = 0; index < expected.sections.length; index++) {
                final MC118AnvilChunk.Section left = expected.sections[index], right = actual.sections[index];
                assertEquals(context + " section " + index, left == null, right == null);
                if (left != null) {
                    assertArrayEquals(context + " sky " + index, left.skyLight, right.skyLight);
                    assertArrayEquals(context + " block " + index, left.blockLight, right.blockLight);
                    assertSame(context + " single " + index, left.singleMaterial, right.singleMaterial);
                }
            }
            for (int y = -64; y < 320; y++) {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        assertSame(context, expected.getMaterial(x, y, z), actual.getMaterial(x, y, z));
                    }
                }
            }
        }
    }

    private static int[] firstPass(MC118AnvilChunk chunk, boolean nativePass, boolean skyLight, boolean blockLight,
                                   boolean leafDistance) {
        System.setProperty(NativeFeatures.LIGHT_PASS, Boolean.toString(nativePass));
        final JavaExportSettings settings = new JavaExportSettings(LEAVE_FLOATING, LEAVE_FLOATING, LEAVE_FLOATING,
                LEAVE_FLOATING, LEAVE_FLOATING, false, false, skyLight, blockLight, leafDistance, false, false, false);
        return new BlockPropertiesCalculator(chunk, DefaultPlugin.JAVA_ANVIL_1_18, null, settings).firstPass(chunk);
    }

    /** Terrain with water, glass, light sources and leaves, some explicit light arrays and some uniform sections. */
    private static MC118AnvilChunk chunk(int seed) {
        final Random random = new Random(seed);
        final Material leaves = Material.get(MC_OAK_LEAVES).withProperty(MC_DISTANCE, "3");
        final Material[] scattered = {GLASS, WATER, TORCH, GLOWSTONE, leaves, Material.get(MC_OAK_LEAVES), DIRT};
        final MC118AnvilChunk chunk = new MC118AnvilChunk(0, 0, -64, 320);
        final int terrain = -64 + random.nextInt(200);
        final int uniformLevel = random.nextBoolean() ? (-4 + random.nextInt(8)) : Integer.MIN_VALUE;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                final int top = terrain + random.nextInt(6);
                for (int y = -64; y <= top + 12; y++) {
                    final Material material;
                    if ((y >> 4) == uniformLevel) {
                        material = STONE;
                    } else if (y <= top) {
                        material = (random.nextInt(50) == 0) ? scattered[random.nextInt(scattered.length)] : STONE;
                    } else if (random.nextInt(25) == 0) {
                        material = scattered[random.nextInt(scattered.length)];
                    } else {
                        continue;
                    }
                    chunk.setMaterial(x, y, z, material);
                }
            }
        }
        if (random.nextBoolean()) {
            // Light arrays that already exist, with arbitrary contents
            for (int i = 0; i < 400; i++) {
                final int x = random.nextInt(16), y = -64 + random.nextInt(384), z = random.nextInt(16);
                chunk.setSkyLightLevel(x, y, z, random.nextInt(16));
                chunk.setBlockLightLevel(x, y, z, random.nextInt(16));
            }
        }
        return chunk;
    }
}
