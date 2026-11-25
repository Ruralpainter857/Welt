package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.util.PerlinNoise;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.pepsoft.worldpainter.Constants.MEDIUM_BLOBS;
import static org.pepsoft.worldpainter.Constants.SMALL_BLOBS;

/**
 * Checks that the native decision of where the Caverns layer carves, {@code (noise + 0.5f) - bias > 0.5f} for a whole
 * column, matches the Java expression for every block, for biases near and far from the boundary.
 */
public class BiasedColumnParityTest {
    @Test
    public void nativeColumnsMatchTheJavaExpression() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final Random random = new Random(20261125L);
        final float[] biases = new float[512];
        final byte[] decisions = new byte[512];
        for (long seed: new long[] {37L, 12_345L + 37, -987_654_321L}) {
            final PerlinNoise noise = new PerlinNoise(seed);
            for (int column = 0; column < 60; column++) {
                final int x = random.nextInt(400_000) - 200_000, y = random.nextInt(400_000) - 200_000;
                final int zFrom = -64 - random.nextInt(10), length = 50 + random.nextInt(400);
                for (int i = 0; i < length; i++) {
                    // Mostly the biases of the layer, sometimes exactly at the value of the noise
                    biases[i] = switch (random.nextInt(4)) {
                        case 0 -> 0.5f * random.nextInt(11) / 10f;
                        case 1 -> noise.getPerlinNoise(x / MEDIUM_BLOBS, y / MEDIUM_BLOBS, (zFrom + i) / SMALL_BLOBS);
                        case 2 -> -0.05f * random.nextInt(6);
                        default -> 0.5f * (1.0f - random.nextInt(16) / 15.0f);
                    };
                }
                for (boolean biasFirst: new boolean[] {false, true}) {
                    assertTrue(NativeSlices.biasedColumn(seed, MEDIUM_BLOBS, SMALL_BLOBS, x, y, zFrom, length, 0.5f,
                            biasFirst, 0.5f, biases, decisions));
                    for (int i = 0; i < length; i++) {
                        final int z = zFrom + i;
                        final float value = noise.getPerlinNoise(x / MEDIUM_BLOBS, y / MEDIUM_BLOBS, z / SMALL_BLOBS);
                        final boolean expected = biasFirst ? ((value - biases[i]) + 0.5f > 0.5f) : (value + 0.5f - biases[i] > 0.5f);
                        assertEquals("seed " + seed + " at " + x + "," + y + "," + z, expected, decisions[i] != 0);
                    }
                }
            }
        }
    }

    @Test
    public void unusableColumnsAreRefused() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final byte[] decisions = new byte[4];
        assertFalse(NativeSlices.biasedColumn(0L, MEDIUM_BLOBS, SMALL_BLOBS, 0, 0, 0, 5, 0.5f, false, 0.5f, new float[5], decisions));
        assertFalse(NativeSlices.biasedColumn(0L, MEDIUM_BLOBS, SMALL_BLOBS, 0, 0, 0, 0, 0.5f, false, 0.5f, new float[4], decisions));
        assertFalse(NativeSlices.biasedColumn(0L, 0f, SMALL_BLOBS, 0, 0, 0, 4, 0.5f, false, 0.5f, new float[4], decisions));
        assertArrayEquals(new byte[4], decisions);
    }
}
