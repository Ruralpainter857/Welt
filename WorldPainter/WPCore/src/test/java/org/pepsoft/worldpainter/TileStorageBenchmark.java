package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.nativeapi.NativeTileStore;

import java.lang.management.ManagementFactory;
import java.lang.ref.Reference;
import java.util.Locale;

/**
 * Memory retained by a large world before and after its idle tiles are parked in native storage, and the cost of
 * parking and restoring them. Arguments: tiles per side (default 32) and the height of the world (default 320).
 *
 * <p>With a third argument {@code save} or {@code load} and a file name as fourth argument, the tiles are written to or
 * read back from that file instead, to measure loading a large world into a small heap (compare
 * {@code -Dwelt.tileStorage.parkOnLoad=false}).
 */
public final class TileStorageBenchmark {
    public static void main(String[] args) throws Exception {
        final int side = (args.length > 0) ? Integer.parseInt(args[0]) : 32;
        final int maxHeight = (args.length > 1) ? Integer.parseInt(args[1]) : 320;
        final int minHeight = (maxHeight > 256) ? -64 : 0;
        if (! NativeTileStore.isAvailable()) {
            throw new IllegalStateException("Native tile storage is not available");
        }
        final HeightMapTileFactory factory = TileFactoryFactory.createNoiseTileFactory(11L, Terrain.GRASS, minHeight,
                maxHeight, 58, 62, false, true, 20f, 1.0);
        if ((args.length > 3) && args[2].equals("load")) {
            load(new java.io.File(args[3]));
            return;
        }
        final long empty = retainedHeap();
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, minHeight, maxHeight), "Surface", 11L,
                factory, Dimension.Anchor.NORMAL_DETAIL);
        for (int x = -side / 2; x < side / 2; x++) {
            for (int y = -side / 2; y < side / 2; y++) {
                final Tile tile = factory.createTile(x, y);
                // Painted biomes, as in an edited world
                for (int cx = 0; cx < 128; cx += 2) {
                    for (int cy = 0; cy < 128; cy += 2) {
                        tile.setLayerValue(Biome.INSTANCE, cx, cy, ((x + cx / 32) & 3) + 1);
                    }
                }
                dimension.addTile(tile);
            }
        }
        final int tiles = dimension.getTileCount();
        if ((args.length > 3) && args[2].equals("save")) {
            try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(args[3])))) {
                out.writeObject(dimension.getTiles().toArray(new Tile[0]));
            }
            System.out.printf(Locale.ROOT, "saved %d tiles%n", tiles);
            return;
        }
        final long loaded = retainedHeap() - empty;
        final long nativeBefore = NativeTileStore.storedBytes();

        long start = System.nanoTime();
        final int planes = TileStorage.compact(0);
        final double parkMs = (System.nanoTime() - start) / 1e6;
        final long parkedHeap = retainedHeap() - empty;
        final long nativeBytes = NativeTileStore.storedBytes() - nativeBefore;

        start = System.nanoTime();
        double checksum = 0;
        for (Tile tile: dimension.getTiles()) {
            checksum += tile.getHeight(64, 64) + tile.getTerrain(3, 3).ordinal();
        }
        final double restoreMs = (System.nanoTime() - start) / 1e6;
        final long restoredHeap = retainedHeap() - empty;

        // Read-only access (as when a zoomed out view renders every tile): the background pass parks the tiles again
        // after a couple of seconds without encoding anything
        final long encodedBefore = ParkedPlane.encodedCount();
        Thread.sleep(4000);
        final long reparkedHeap = retainedHeap() - empty;
        final long reencoded = ParkedPlane.encodedCount() - encodedBefore;

        System.out.printf(Locale.ROOT, "tiles=%d height=%d..%d planes_parked=%d%n", tiles, minHeight, maxHeight, planes);
        System.out.printf(Locale.ROOT, "heap_loaded_bytes=%d heap_parked_bytes=%d native_bytes=%d heap_restored_bytes=%d%n",
                loaded, parkedHeap, nativeBytes, restoredHeap);
        System.out.printf(Locale.ROOT, "per_tile_loaded=%d per_tile_parked=%d (heap %d + native %d)%n",
                loaded / tiles, (parkedHeap + nativeBytes) / tiles, parkedHeap / tiles, nativeBytes / tiles);
        System.out.printf(Locale.ROOT, "park_ms=%.1f restore_all_ms=%.1f checksum=%.1f%n", parkMs, restoreMs, checksum);
        System.out.printf(Locale.ROOT, "heap_after_background_repark_bytes=%d planes_reencoded=%d%n", reparkedHeap, reencoded);
        // Keep the world reachable until every measurement has been taken
        Reference.reachabilityFence(dimension);
    }

    private static void load(java.io.File file) throws Exception {
        final long empty = retainedHeap();
        final long start = System.nanoTime();
        final Tile[] tiles;
        try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(file)))) {
            tiles = (Tile[]) in.readObject();
        }
        final double loadMs = (System.nanoTime() - start) / 1e6;
        // What the background compaction pass does to freshly loaded tiles
        for (Tile tile: tiles) {
            tile.parkPlanes(TileStorage.isParkingOnLoad() ? 1000 : Integer.MAX_VALUE);
        }
        int parked = 0;
        for (Tile tile: tiles) {
            parked += tile.isParked() ? 1 : 0;
        }
        System.out.printf(Locale.ROOT, "loaded %d tiles (%d parked) in %.1f ms, heap_retained_bytes=%d native_bytes=%d max_heap=%d%n",
                tiles.length, parked, loadMs, retainedHeap() - empty, NativeTileStore.storedBytes(), Runtime.getRuntime().maxMemory());
        Reference.reachabilityFence(tiles);
    }

    /** Heap in use after repeated full collections; an estimate for benchmarks only. */
    private static long retainedHeap() throws InterruptedException {
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(50);
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
}
