package org.pepsoft.worldpainter;

import org.junit.Test;

import java.awt.Point;
import java.util.concurrent.*;

import static org.junit.Assert.*;

/** Threads remember the tile they last looked up; adding or removing tiles must never let them see a stale one. */
public class DimensionTileLookupTest {
    @Test
    public void lookupsFollowAddedAndRemovedTiles() {
        final HeightMapTileFactory factory = TileFactoryFactory.createNoiseTileFactory(3L, Terrain.GRASS, -64, 320, 58,
                62, false, true, 20f, 1.0);
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Surface", 3L, factory,
                Dimension.Anchor.NORMAL_DETAIL);
        assertNull(dimension.getTile(2, 5));
        assertNull(dimension.getTile(2, 5));
        final Tile first = factory.createTile(2, 5);
        dimension.addTile(first);
        assertSame(first, dimension.getTile(2, 5));
        assertSame(first, dimension.getTile(2, 5));
        dimension.removeTile(new Point(2, 5));
        assertNull(dimension.getTile(2, 5));
        final Tile second = factory.createTile(2, 5);
        dimension.addTile(second);
        assertSame(second, dimension.getTile(2, 5));
        dimension.removeTiles(java.util.List.of(new Point(2, 5)));
        assertNull(dimension.getTile(2, 5));
    }

    @Test
    public void lookupsAreSeparatePerDimension() {
        final HeightMapTileFactory factory = TileFactoryFactory.createNoiseTileFactory(3L, Terrain.GRASS, -64, 320, 58,
                62, false, true, 20f, 1.0);
        final Dimension one = new Dimension(new World2(TestData.PLATFORM, -64, 320), "One", 3L, factory, Dimension.Anchor.NORMAL_DETAIL);
        final Dimension other = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Other", 3L, factory, Dimension.Anchor.NORMAL_DETAIL);
        final Tile tile = factory.createTile(0, 0);
        one.addTile(tile);
        assertSame(tile, one.getTile(0, 0));
        assertNull(other.getTile(0, 0));
        assertSame(tile, one.getTile(0, 0));
    }

    @Test
    public void otherThreadsSeeChanges() throws Exception {
        final HeightMapTileFactory factory = TileFactoryFactory.createNoiseTileFactory(3L, Terrain.GRASS, -64, 320, 58,
                62, false, true, 20f, 1.0);
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Surface", 3L, factory,
                Dimension.Anchor.NORMAL_DETAIL);
        final ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            assertNull(reader.submit(() -> dimension.getTile(1, 1)).get());
            final Tile tile = factory.createTile(1, 1);
            dimension.addTile(tile);
            assertSame(tile, reader.submit(() -> dimension.getTile(1, 1)).get());
            dimension.removeTile(new Point(1, 1));
            assertNull(reader.submit(() -> dimension.getTile(1, 1)).get());
        } finally {
            reader.shutdown();
        }
    }
}
