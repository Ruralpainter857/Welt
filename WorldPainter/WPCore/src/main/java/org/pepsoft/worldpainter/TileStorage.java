package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.nativeapi.NativeTileStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the cell planes of idle tiles in compact native storage.
 *
 * <p>Tiles record the tick of a coarse clock whenever their data is accessed. A background thread advances the clock
 * once per second and parks the planes of tiles in the tracked dimensions that have not been accessed for a while (see
 * {@link Tile#parkPlanes(int)}). Tiles that were only read since they were last restored are parked again after a
 * couple of seconds, at no cost, as are all tiles while the Java heap is filling up. Tiles read from a saved world count
 * as idle from the start, so they are parked by the next pass. A parked tile restores its planes on the next access, so
 * this only changes where idle data lives, not what any reader observes.
 *
 * <p>Parking does not shrink the heap by itself: the arrays it replaces stay allocated until the next collection, and
 * an idle editor allocates too little to cause one, so the JVM would keep the memory of a freshly loaded world
 * indefinitely. When a burst of parking has moved a substantial amount of data, the thread therefore requests a
 * collection once the burst is over, at most once a minute, which lets the JVM return the memory to the operating
 * system. The heap then holds little more than the live data, so the pause is short.
 *
 * <p>System properties: {@code welt.tileStorage.native} ({@code false} disables native storage altogether),
 * {@code welt.tileStorage.idleSeconds} (how long a tile must be idle before it is parked, 15 by default),
 * {@code welt.tileStorage.parkOnLoad} ({@code false} treats freshly loaded tiles as just accessed) and
 * {@code welt.tileStorage.releaseHeap} ({@code false} never requests a collection).
 */
final class TileStorage {
    private TileStorage() {
        // Utility class
    }

    /** The current tick of the access clock. */
    static int now() {
        return clock;
    }

    /** Whether freshly deserialized tiles count as idle from the start. */
    static boolean isParkingOnLoad() {
        return PARK_ON_LOAD;
    }

    /** Park idle tiles of this dimension from now on. The dimension is only weakly referenced. */
    static void track(Dimension dimension) {
        if ((! ENABLED) || unavailable) {
            return;
        }
        synchronized (DIMENSIONS) {
            DIMENSIONS.removeIf(reference -> reference.get() == null);
            DIMENSIONS.add(new WeakReference<>(dimension));
            if (compactor == null) {
                compactor = new Thread(TileStorage::run, "Tile storage compactor");
                compactor.setDaemon(true);
                compactor.setPriority(Thread.MIN_PRIORITY);
                compactor.start();
            }
        }
    }

    /**
     * Park every tile of the tracked dimensions that has been idle for at least {@code idleTicks} ticks.
     *
     * @return The number of planes parked.
     */
    static int compact(int idleTicks) {
        final List<Dimension> dimensions = new ArrayList<>();
        synchronized (DIMENSIONS) {
            for (WeakReference<Dimension> reference: DIMENSIONS) {
                final Dimension dimension = reference.get();
                if (dimension != null) {
                    dimensions.add(dimension);
                }
            }
        }
        int parked = 0;
        for (Dimension dimension: dimensions) {
            for (Tile tile: dimension.getTilesSnapshot()) {
                parked += tile.parkPlanes(idleTicks);
            }
        }
        return parked;
    }

    private static void run() {
        // Loading the native library can take a moment; it happens here rather than on the thread creating a dimension
        if (! NativeTileStore.isAvailable()) {
            unavailable = true;
            synchronized (DIMENSIONS) {
                DIMENSIONS.clear();
            }
            return;
        }
        try {
            int parkedSinceRelease = 0;
            int lastRelease = -RELEASE_INTERVAL_SECONDS;
            for (;;) {
                Thread.sleep(1000);
                clock++;
                try {
                    final int parked = compact(isHeapUnderPressure() ? PRESSURE_IDLE_SECONDS : IDLE_SECONDS);
                    if ((parked > 0) && logger.isDebugEnabled()) {
                        logger.debug("Parked {} idle tile planes; {} bytes in native storage", parked,
                                NativeTileStore.storedBytes());
                    }
                    parkedSinceRelease += parked;
                    if (RELEASE_HEAP && (parked == 0) && (parkedSinceRelease >= RELEASE_PLANES)
                            && (clock - lastRelease >= RELEASE_INTERVAL_SECONDS)) {
                        releaseHeap(parkedSinceRelease);
                        parkedSinceRelease = 0;
                        lastRelease = clock;
                    }
                } catch (RuntimeException e) {
                    // Parking is an optimisation; never let one failure stop it for the rest of the session
                    logger.error("Could not park idle tiles", e);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Collect the arrays that parking replaced, so that the JVM can return their memory to the operating system. */
    @SuppressWarnings("CallToSystemGC") // Deliberate; see the class documentation
    private static void releaseHeap(int planes) {
        final Runtime runtime = Runtime.getRuntime();
        final long before = runtime.totalMemory();
        final long start = System.nanoTime();
        System.gc();
        if (logger.isDebugEnabled()) {
            logger.debug("Released the heap after parking {} planes in {} ms; committed heap {} -> {} bytes", planes,
                    (System.nanoTime() - start) / 1_000_000, before, runtime.totalMemory());
        }
    }

    /** Whether more than 70% of the maximum heap is in use. */
    static boolean isHeapUnderPressure() {
        final Runtime runtime = Runtime.getRuntime();
        final long used = runtime.totalMemory() - runtime.freeMemory();
        return used > runtime.maxMemory() * PRESSURE_THRESHOLD;
    }

    private static volatile int clock;
    private static volatile boolean unavailable;
    private static Thread compactor;

    private static final List<WeakReference<Dimension>> DIMENSIONS = new ArrayList<>();
    private static final int IDLE_SECONDS = Math.max(Integer.getInteger("welt.tileStorage.idleSeconds", 15), 2);
    private static final int PRESSURE_IDLE_SECONDS = 2;
    private static final double PRESSURE_THRESHOLD = 0.7;
    private static final boolean ENABLED = ! "false".equalsIgnoreCase(System.getProperty("welt.tileStorage.native"));
    private static final boolean PARK_ON_LOAD = ! "false".equalsIgnoreCase(System.getProperty("welt.tileStorage.parkOnLoad"));
    private static final boolean RELEASE_HEAP = ! "false".equalsIgnoreCase(System.getProperty("welt.tileStorage.releaseHeap"));
    /** Parked planes that make a collection worthwhile: several megabytes even for the smallest planes. */
    private static final int RELEASE_PLANES = 512;
    private static final int RELEASE_INTERVAL_SECONDS = 60;
    private static final Logger logger = LoggerFactory.getLogger(TileStorage.class);
}
