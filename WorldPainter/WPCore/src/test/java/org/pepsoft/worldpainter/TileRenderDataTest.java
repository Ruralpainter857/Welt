package org.pepsoft.worldpainter;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;

/** Checks the render snapshot of a tile against the tile's own getters, for short and tall tiles. */
public class TileRenderDataTest {
    @Test
    public void renderHeightsAreTheRoundedHeightsOfTheTile() {
        final Random random = new Random(20261125);
        for (int[] range: new int[][] {{0, 256}, {-64, 320}, {-2032, 2032}, {-64, 128}}) {
            final Tile tile = new Tile(0, 0, range[0], range[1]);
            for (int y = 0; y < 128; y++) {
                for (int x = 0; x < 128; x++) {
                    // Whole and half heights included, where rounding has to break ties
                    final float height = (random.nextInt(4) == 0)
                            ? range[0] + random.nextInt(range[1] - range[0]) + ((random.nextBoolean()) ? 0.5f : 0f)
                            : range[0] + random.nextFloat() * (range[1] - range[0] - 1);
                    tile.setHeight(x, y, height);
                    tile.setWaterLevel(x, y, range[0] + random.nextInt(range[1] - range[0]));
                }
            }
            final float[] heights = new float[16384];
            final int[] intHeights = new int[16384], waterLevels = new int[16384];
            tile.copyRenderHeightDataTo(heights, intHeights, waterLevels);
            for (int y = 0; y < 128; y++) {
                for (int x = 0; x < 128; x++) {
                    final int cell = x + y * 128;
                    final String context = "range " + range[0] + ".." + range[1] + " at " + x + "," + y;
                    assertEquals(context, tile.getHeight(x, y), heights[cell], 0f);
                    assertEquals(context, Math.round(tile.getHeight(x, y)), intHeights[cell]);
                    assertEquals(context, tile.getWaterLevel(x, y), waterLevels[cell]);
                }
            }
        }
    }
}
