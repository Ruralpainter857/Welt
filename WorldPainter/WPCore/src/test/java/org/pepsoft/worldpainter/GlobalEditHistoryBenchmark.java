package org.pepsoft.worldpainter;

import org.pepsoft.util.undo.UndoManager;
import org.pepsoft.worldpainter.nativeapi.NativeTileStore;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.util.Locale;

/**
 * Memory retained by the undo history of a large world after operations that change every tile, such as a global
 * height adjustment or repainting the biomes, and after local edits. Arguments: tiles per side (default 32), the number
 * of global operations (default 4) and what they change, {@code heights} (the default) or {@code biomes}.
 */
public final class GlobalEditHistoryBenchmark {
    public static void main(String[] args) throws Exception {
        final int side = (args.length > 0) ? Integer.parseInt(args[0]) : 32;
        final int operations = (args.length > 1) ? Integer.parseInt(args[1]) : 4;
        final boolean biomes = (args.length > 2) && args[2].equals("biomes");
        final HeightMapTileFactory factory = TileFactoryFactory.createNoiseTileFactory(13L, Terrain.GRASS, -64, 320, 58,
                62, false, true, 20f, 1.0);
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Surface", 13L, factory,
                Dimension.Anchor.NORMAL_DETAIL);
        for (int x = -side / 2; x < side / 2; x++) {
            for (int y = -side / 2; y < side / 2; y++) {
                dimension.addTile(factory.createTile(x, y));
            }
        }
        final UndoManager undo = new UndoManager(101);
        dimension.registerUndoManager(undo);
        final long baseline = retainedHeap();
        final long nativeBaseline = NativeTileStore.storedBytes();
        System.out.printf(Locale.ROOT, "tiles=%d baseline_heap_bytes=%d%n", dimension.getTileCount(), baseline);
        long previous = baseline, previousNative = nativeBaseline;
        for (int operation = 1; operation <= operations; operation++) {
            dimension.armSavePoint();
            final long start = System.nanoTime();
            for (Tile tile: dimension.getTiles()) {
                tile.inhibitEvents();
                try {
                    for (int x = 0; x < 128; x++) {
                        for (int y = 0; y < 128; y++) {
                            if (biomes) {
                                tile.setLayerValue(org.pepsoft.worldpainter.layers.Biome.INSTANCE, x, y,
                                        Math.floorMod((int) (6 + 5 * Math.sin((x + tile.getX() * 128) / 23.0) * Math.cos((y + tile.getY() * 128) / 17.0)) + operation, 12));
                            } else {
                                tile.setRawHeight(x, y, tile.getRawHeight(x, y) + 96 + operation);
                            }
                        }
                    }
                } finally {
                    tile.releaseEvents();
                }
            }
            final double editMs = (System.nanoTime() - start) / 1e6;
            final long heap = retainedHeap(), stored = NativeTileStore.storedBytes();
            System.out.printf(Locale.ROOT, "global_operation=%d edit_ms=%.0f history_heap_delta_bytes=%d history_native_delta_bytes=%d%n",
                    operation, editMs, heap - previous, stored - previousNative);
            previous = heap;
            previousNative = stored;
        }
        // A local edit after the global ones
        dimension.armSavePoint();
        final Tile tile = dimension.getTile(0, 0);
        tile.setRawHeight(5, 5, tile.getRawHeight(5, 5) + 256);
        final long heap = retainedHeap();
        System.out.printf(Locale.ROOT, "local_edit history_heap_delta_bytes=%d total_history_bytes=%d%n", heap - previous,
                heap - baseline + NativeTileStore.storedBytes() - nativeBaseline);
        final long start = System.nanoTime();
        for (int operation = 0; operation <= operations; operation++) {
            undo.undo();
        }
        System.out.printf(Locale.ROOT, "undo_all_ms=%.0f check=%d%n", (System.nanoTime() - start) / 1e6,
                dimension.getTile(0, 0).getRawHeight(5, 5));
        Reference.reachabilityFence(dimension);
    }

    private static long retainedHeap() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(50);
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
}
