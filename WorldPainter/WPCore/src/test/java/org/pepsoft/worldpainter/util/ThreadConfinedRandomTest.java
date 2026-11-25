package org.pepsoft.worldpainter.util;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;

public class ThreadConfinedRandomTest {
    @Test
    public void drawsTheSameNumbersAsJavaUtilRandom() {
        for (long seed: new long[] {0L, 1L, -1L, 42L, Long.MIN_VALUE, Long.MAX_VALUE, 0x5DEECE66DL}) {
            final Random expected = new Random(seed), actual = new ThreadConfinedRandom(seed);
            for (int i = 0; i < 1000; i++) {
                assertEquals(expected.nextInt(), actual.nextInt());
                assertEquals(expected.nextInt(1000), actual.nextInt(1000));
                // A bound just above a power of two, which rejects draws most often
                assertEquals(expected.nextInt((1 << 30) + 1), actual.nextInt((1 << 30) + 1));
                assertEquals(expected.nextLong(), actual.nextLong());
                assertEquals(expected.nextBoolean(), actual.nextBoolean());
                assertEquals(expected.nextFloat(), actual.nextFloat(), 0f);
                assertEquals(expected.nextDouble(), actual.nextDouble(), 0.0);
                assertEquals(expected.nextGaussian(), actual.nextGaussian(), 0.0);
                if ((i % 100) == 99) {
                    expected.setSeed(seed + i);
                    actual.setSeed(seed + i);
                }
            }
        }
    }
}
