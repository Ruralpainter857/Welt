package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Checks that the points of zoomed out views sampled by Rust, straight from the planes a tile keeps in native memory,
 * are the ones the Java loop assembles, for tall and low tiles, for parked tiles, and at every zoom level.
 */
public class RenderPointSamplingTest {
    @Test
    public void rustSamplesTheSamePointsAsJava() {
        assumeTrue(NativeLoader.areSlicesAvailable());
        final Random random = new Random(11);
        for (int[] range: new int[][] {{0, 256}, {-64, 320}, {-2032, 2032}, {40000, 40320}}) {
            for (boolean parked: new boolean[] {false, true}) {
                final Tile tile = randomTile(random, range[0], range[1]);
                // Make sure the comparison does not silently fall back to the Java loop
                final boolean tall = tile.tallHeights != null;
                final ByteBuffer frame = ByteBuffer.allocateDirect(4096 * 41 + 64).order(ByteOrder.nativeOrder());
                assertTrue(NativeSlices.sampleRenderPoints(tile.terrainGrid.address(),
                        tall ? tile.tallHeights.address() : tile.lowHeights.address(),
                        tall ? tile.tallWater.address() : tile.lowWater.address(), tall, tile.getMinHeight(), 1,
                        NativeGrid.directAddress(frame, 1, frame.capacity()), frame.capacity(), 0, 4096, 4096 * 21));
                if (parked) {
                    assertTrue(tile.parkPlanes(0) > 0);
                }
                for (int shift = 1; shift <= 7; shift++) {
                    final String context = "range " + range[0] + ".." + range[1] + (parked ? " parked" : "") + " shift " + shift;
                    final int width = 128 >> shift, area = width * width;
                    // A heap buffer takes the Java loop, a direct one in native order the Rust sampler
                    final int heights = ((8 + area + 3) & ~3) + 8, wets = heights + area * 20, length = wets + area * 20 + 8;
                    final ByteBuffer java = ByteBuffer.allocate(length).order(ByteOrder.nativeOrder());
                    final ByteBuffer rust = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder());
                    tile.copySampledRenderPoints(shift, java, 8, heights, wets);
                    tile.copySampledRenderPoints(shift, rust, 8, heights, wets);
                    for (int i = 0; i < length; i++) {
                        if (java.get(i) != rust.get(i)) {
                            fail(context + ": byte " + i + " differs");
                        }
                    }
                }
                if (parked) {
                    assertTrue(tile.isParked());
                }
            }
        }
    }

    private static Tile randomTile(Random random, int minHeight, int maxHeight) {
        final Tile tile = new Tile(0, 0, minHeight, maxHeight);
        tile.inhibitEvents();
        try {
            for (int x = 0; x < 128; x++) {
                for (int y = 0; y < 128; y++) {
                    final float height = minHeight + random.nextFloat() * (maxHeight - minHeight - 1);
                    tile.setHeight(x, y, (random.nextInt(5) == 0) ? Math.round(height) + 0.5f : height);
                    tile.setWaterLevel(x, y, minHeight + random.nextInt(maxHeight - minHeight));
                    tile.setTerrain(x, y, Terrain.values()[random.nextInt(Terrain.values().length)]);
                }
            }
        } finally {
            tile.releaseEvents();
        }
        return tile;
    }
}
