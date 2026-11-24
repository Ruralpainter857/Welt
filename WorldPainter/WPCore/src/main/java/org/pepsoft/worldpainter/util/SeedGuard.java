package org.pepsoft.worldpainter.util;

/**
 * Lets noise generators that are shared between threads, such as those of a terrain, be seeded when they are first
 * needed for a seed, without a thread ever using them half seeded: the seed only counts as set once every generator
 * of the group has been seeded for it.
 *
 * <pre>
 * if (! seeding.isSeededFor(seed)) {
 *     seeding.seed(seed, () -&gt; {
 *         noise.setSeed(seed + OFFSET);
 *         otherNoise.setSeed(seed + OTHER_OFFSET);
 *     });
 * }
 * </pre>
 *
 * <p>Generators seeded through a guard must not be used with two different seeds at the same time.
 */
public final class SeedGuard {
    /** Whether the generators are completely seeded for {@code seed}. */
    public boolean isSeededFor(long seed) {
        return ready && (seededFor == seed);
    }

    /**
     * Run {@code seeding}, which seeds the generators for {@code seed}, unless another thread already did. Returns
     * once they are seeded for it.
     */
    public synchronized void seed(long seed, Runnable seeding) {
        if (! isSeededFor(seed)) {
            seeding.run();
            // Published after the generators, so that a thread which sees it also sees them seeded
            seededFor = seed;
            ready = true;
        }
    }

    private volatile long seededFor;
    private volatile boolean ready;
}
