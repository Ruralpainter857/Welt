package org.pepsoft.minecraft;

import org.junit.Test;

import static org.junit.Assert.*;

public class ScheduledTicksTest {
    @Test
    public void fluidTickDelaysAreReproducibleAndSpreadOverThirtyTicks() {
        final int[] counts = new int[31];
        for (int x = -64; x < 64; x++) {
            for (int y = -64; y < 64; y += 3) {
                for (int z = -64; z < 64; z += 7) {
                    final int delay = ScheduledTicks.fluidTickDelay(x, y, z);
                    assertTrue(delay >= 1 && delay <= 30);
                    assertEquals(delay, ScheduledTicks.fluidTickDelay(x, y, z));
                    counts[delay]++;
                }
            }
        }
        final int total = 128 * 43 * 19;
        for (int delay = 1; delay <= 30; delay++) {
            // Each delay within a fifth of an even share
            assertEquals("delay " + delay, total / 30.0, counts[delay], total / 30.0 / 5);
        }
        // Neighbouring fluid blocks are spread over different ticks
        assertNotEquals(ScheduledTicks.fluidTickDelay(0, 62, 0), ScheduledTicks.fluidTickDelay(1, 62, 0));
    }
}
