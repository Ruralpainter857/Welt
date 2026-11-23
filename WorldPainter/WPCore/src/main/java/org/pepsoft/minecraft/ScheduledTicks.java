package org.pepsoft.minecraft;

/**
 * Delays of the fluid ticks scheduled in exported chunks.
 */
final class ScheduledTicks {
    private ScheduledTicks() {
        // Utility class
    }

    /**
     * The delay, from 1 to 30 game ticks, of a fluid tick at the specified world coordinates. Like the random delay
     * it replaces, it keeps neighbouring fluid blocks from all updating in the same game tick, but it depends only on
     * the position, so that exporting the same world twice writes the same chunks.
     */
    static int fluidTickDelay(int x, int y, int z) {
        long hash = (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        hash = (hash ^ (hash >>> 31)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 29)) * 0x94D049BB133111EBL;
        return (int) Long.remainderUnsigned(hash ^ (hash >>> 32), 30) + 1;
    }
}
