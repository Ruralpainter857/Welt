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
 * once per second and periodically parks the planes of tiles in the tracked dimensions that have not been accessed for
 * a while (see {@link Tile#parkPlanes(int)}). A parked tile restores its planes on the next access, so this only
 * changes where idle data lives, not what any reader observes.
 *
 * <p>System properties: {@code welt.tileStorage.native} ({@code false} disables native storage altogether) and
 * {@code welt.tileStorage.idleSeconds} (how long a tile must be idle before it is parked, 15 by default).
 */
final class TileStorage {
    private TileStorage() {
        // Utility class
    }

    /** The current tick of the access clock. */
    static int now() {
        return clock;
    }

    /** Park idle tiles of this dimension from now on. The dimension is only weakly referenced. */
    static void track(Dimension dimension) {
        if (! NativeTileStore.isAvailable()) {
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
        try {
            for (;;) {
                Thread.sleep(1000);
                clock++;
                if ((clock % SCAN_INTERVAL) == 0) {
                    try {
                        final int parked = compact(IDLE_SECONDS);
                        if ((parked > 0) && logger.isDebugEnabled()) {
                            logger.debug("Parked {} idle tile planes; {} bytes in native storage", parked,
                                    NativeTileStore.storedBytes());
                        }
                    } catch (RuntimeException e) {
                        // Parking is an optimisation; never let one failure stop it for the rest of the session
                        logger.error("Could not park idle tiles", e);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static volatile int clock;
    private static Thread compactor;

    private static final List<WeakReference<Dimension>> DIMENSIONS = new ArrayList<>();
    private static final int IDLE_SECONDS = Math.max(Integer.getInteger("welt.tileStorage.idleSeconds", 15), 2);
    private static final int SCAN_INTERVAL = 5;
    private static final Logger logger = LoggerFactory.getLogger(TileStorage.class);
}
