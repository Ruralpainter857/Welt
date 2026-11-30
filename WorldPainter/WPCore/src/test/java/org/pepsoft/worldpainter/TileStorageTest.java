package org.pepsoft.worldpainter;

import org.junit.Before;
import org.junit.Test;
import org.pepsoft.util.undo.UndoManager;
import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.layers.Dirty;
import org.pepsoft.worldpainter.layers.Frost;
import org.pepsoft.worldpainter.layers.River;
import org.pepsoft.worldpainter.nativeapi.NativeTileStore;

import java.awt.Point;
import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Parking tile planes in native storage must never change what readers, undo or saving observe. */
public class TileStorageTest {
    @Before
    public void requireNativeStorage() {
        assumeTrue("native tile storage is not available", NativeTileStore.isAvailable());
    }

    @Test
    public void planesRoundTripExactly() {
        final Random random = new Random(7);
        final byte[] bytes = new byte[NativeTileStore.CELLS];
        final short[] shorts = new short[NativeTileStore.CELLS];
        final int[] ints = new int[NativeTileStore.CELLS];
        for (int pattern = 0; pattern < 4; pattern++) {
            for (int i = 0; i < NativeTileStore.CELLS; i++) {
                final int value = switch (pattern) {
                    case 0 -> 62;
                    case 1 -> i % 5;
                    case 2 -> (int) (Math.sin(i % 128 / 9.0) * 3000 + Math.cos(i / 128 / 13.0) * 2000) * 256 / 100;
                    default -> random.nextInt();
                };
                bytes[i] = (byte) value;
                shorts[i] = (short) value;
                ints[i] = (pattern == 3) ? value : (value - 16384);
            }
            final long byteHandle = NativeTileStore.store(bytes), shortHandle = NativeTileStore.store(shorts);
            final long intHandle = NativeTileStore.store(ints);
            try {
                final byte[] byteCopy = new byte[NativeTileStore.CELLS];
                final short[] shortCopy = new short[NativeTileStore.CELLS];
                final int[] intCopy = new int[NativeTileStore.CELLS];
                assertTrue(NativeTileStore.load(byteHandle, byteCopy));
                assertTrue(NativeTileStore.load(shortHandle, shortCopy));
                assertTrue(NativeTileStore.load(intHandle, intCopy));
                assertArrayEquals(bytes, byteCopy);
                assertArrayEquals(shorts, shortCopy);
                assertArrayEquals(ints, intCopy);
                // The handle remembers its cell type
                assertFalse(NativeTileStore.load(byteHandle, intCopy));
                assertArrayEquals(ints, intCopy);
                if (pattern == 0) {
                    assertTrue(NativeTileStore.encodedSize(intHandle) < 16);
                } else if (pattern == 1) {
                    // Five distinct values take four bits per cell
                    assertTrue(NativeTileStore.encodedSize(intHandle) <= NativeTileStore.CELLS / 2 + 32);
                }
            } finally {
                NativeTileStore.release(byteHandle);
                NativeTileStore.release(shortHandle);
                NativeTileStore.release(intHandle);
            }
        }
    }

    @Test
    public void parkedTilesReadTheSameAndRestoreOnAccess() throws Exception {
        for (int maxHeight: new int[] {256, 320}) {
            final Tile tile = paintedTile(0, maxHeight);
            final Tile reference = paintedTile(0, maxHeight);
            // Heights, water levels, terrain, the byte layer map and the bit layers
            assertEquals(5, tile.parkPlanes(0));
            assertTrue(tile.isParked());
            // A second request finds nothing left to park
            assertEquals(0, tile.parkPlanes(0));
            assertSameContent(reference, tile);
            assertFalse(tile.isParked());
        }
    }

    @Test
    public void edgesOfParkedTilesAreReadWithoutDecodingTheirPlanes() throws Exception {
        for (int maxHeight: new int[] {256, 320}) {
            for (boolean history: new boolean[] {false, true}) {
                final String context = "maxHeight " + maxHeight + (history ? " with undo" : "");
                final Tile tile = paintedTile(0, maxHeight), reference = paintedTile(0, maxHeight);
                if (history) {
                    final UndoManager undo = new UndoManager(8);
                    tile.register(undo);
                    undo.armSavePoint();
                }
                assertTrue(context, tile.parkPlanes(0) > 0);
                final long peeksBefore = ParkedPlane.peekCount(), edgesBefore = ParkedPlane.edgeReadCount();
                // The cells the views read from the tiles next to the one they draw, along all four edges
                for (int i = 0; i < 128; i++) {
                    for (int[] cell: new int[][] {{i, 0}, {i, 127}, {0, i}, {127, i}}) {
                        final long point = tile.getRenderPoint(cell[0], cell[1]);
                        assertEquals(context, reference.getIntHeight(cell[0], cell[1]), (int) (point >> 32));
                        assertEquals(context, reference.getWaterLevel(cell[0], cell[1]), (int) point);
                    }
                }
                assertTrue(context, tile.isParked());
                assertTrue(context, ParkedPlane.edgeReadCount() > edgesBefore);
                if (maxHeight > 256) {
                    // Heights and water levels of tall tiles are two and four byte planes, which keep their edges
                    assertEquals(context, peeksBefore, ParkedPlane.peekCount());
                }
                assertSameContent(reference, tile);
            }
        }
    }

    @Test
    public void renderingParkedTilesLeavesThemParked() throws Exception {
        for (int maxHeight: new int[] {256, 320}) {
            for (boolean history: new boolean[] {false, true}) {
                final String context = "maxHeight " + maxHeight + (history ? " with undo" : "");
                final Tile tile = paintedTile(0, maxHeight), reference = paintedTile(0, maxHeight);
                if (history) {
                    final UndoManager undo = new UndoManager(8);
                    tile.register(undo);
                    undo.armSavePoint();
                }
                assertTrue(context, tile.parkPlanes(0) > 0);
                assertTrue(context, tile.isParked());
                final long peeksBefore = ParkedPlane.peekCount();
                for (int shift: new int[] {1, 3, 7}) {
                    final int width = 128 >> shift, area = width * width;
                    final byte[] expectedTerrain = new byte[area], actualTerrain = new byte[area];
                    reference.copySampledTerrainOrdinals(shift, expectedTerrain);
                    tile.copySampledTerrainOrdinals(shift, actualTerrain);
                    assertArrayEquals(context, expectedTerrain, actualTerrain);

                    final FloatBuffer expectedHeights = FloatBuffer.allocate(area), actualHeights = FloatBuffer.allocate(area);
                    reference.copySampledRenderHeights(shift, expectedHeights);
                    tile.copySampledRenderHeights(shift, actualHeights);
                    assertArrayEquals(context, expectedHeights.array(), actualHeights.array(), 0f);

                    final ByteBuffer expectedPoints = ByteBuffer.allocate(area * 41), actualPoints = ByteBuffer.allocate(area * 41);
                    reference.copySampledRenderPoints(shift, expectedPoints, 0, area, area * 21);
                    tile.copySampledRenderPoints(shift, actualPoints, 0, area, area * 21);
                    assertArrayEquals(context, expectedPoints.array(), actualPoints.array());

                    final ByteBuffer expectedLayer = ByteBuffer.allocate(area), actualLayer = ByteBuffer.allocate(area);
                    reference.copySampledLayerPlane(Biome.INSTANCE, 8, shift, expectedLayer, 0);
                    tile.copySampledLayerPlane(Biome.INSTANCE, 8, shift, actualLayer, 0);
                    assertArrayEquals(context, expectedLayer.array(), actualLayer.array());
                }
                // Full resolution
                final int cells = 128 * 128;
                final float[] expectedFloats = new float[cells], actualFloats = new float[cells];
                final int[] expectedInts = new int[cells], actualInts = new int[cells];
                final int[] expectedWater = new int[cells], actualWater = new int[cells];
                final byte[] expectedOrdinals = new byte[cells], actualOrdinals = new byte[cells];
                reference.copyRenderDataTo(expectedFloats, expectedInts, expectedWater, expectedOrdinals);
                tile.copyRenderDataTo(actualFloats, actualInts, actualWater, actualOrdinals);
                assertArrayEquals(context, expectedFloats, actualFloats, 0f);
                assertArrayEquals(context, expectedInts, actualInts);
                assertArrayEquals(context, expectedWater, actualWater);
                assertArrayEquals(context, expectedOrdinals, actualOrdinals);
                final ByteBuffer expectedPlane = ByteBuffer.allocate(cells), actualPlane = ByteBuffer.allocate(cells);
                reference.copyCombinedLayerPlane(null, 8, expectedPlane, 0);
                tile.copyCombinedLayerPlane(null, 8, actualPlane, 0);
                assertArrayEquals(context, expectedPlane.array(), actualPlane.array());
                reference.copyCombinedLayerPlane(Biome.INSTANCE, 8, expectedPlane, 0);
                tile.copyCombinedLayerPlane(Biome.INSTANCE, 8, actualPlane, 0);
                assertArrayEquals(context, expectedPlane.array(), actualPlane.array());
                final byte[] expectedValues = new byte[cells], actualValues = new byte[cells];
                assertTrue(reference.copyLayerValues(Biome.INSTANCE, 0, 0, 128, 128, expectedValues, 0));
                assertTrue(tile.copyLayerValues(Biome.INSTANCE, 0, 0, 128, 128, actualValues, 0));
                assertArrayEquals(context, expectedValues, actualValues);
                for (int i = 0; i < 128; i++) {
                    final long point = tile.getRenderPoint(i, 127 - i);
                    assertEquals(context, reference.getIntHeight(i, 127 - i), (int) (point >> 32));
                    assertEquals(context, reference.getWaterLevel(i, 127 - i), (int) point);
                }
                assertTrue(context + ": rendering restored the tile", tile.isParked());
                assertTrue(context + ": parked planes were not read natively", ParkedPlane.peekCount() > peeksBefore);
                assertSameContent(reference, tile);
            }
        }
    }

    @Test
    public void sharedPlanesAndCustomTilesStayInJava() {
        final Tile fresh = new Tile(0, 0, -64, 320);
        assertEquals(0, fresh.parkPlanes(0));
        final Tile custom = new Tile(0, 0, -64, 320) { };
        custom.setHeight(1, 2, 70.5f);
        assertEquals(0, custom.parkPlanes(0));
        final Tile inhibited = paintedTile(1, 320);
        inhibited.inhibitEvents();
        try {
            assertEquals(0, inhibited.parkPlanes(0));
        } finally {
            inhibited.releaseEvents();
        }
    }

    @Test
    public void recentlyAccessedTilesAreNotParked() {
        final Tile tile = paintedTile(0, 320);
        tile.getHeight(5, 5);
        assertEquals(0, tile.parkPlanes(Integer.MAX_VALUE));
        assertFalse(tile.isParked());
    }

    @Test
    public void undoAndRedoSeeParkedPlanes() throws Exception {
        final Tile tile = paintedTile(0, 320);
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        undo.armSavePoint();
        final float original = tile.getHeight(10, 20);
        tile.setHeight(10, 20, original + 5);
        tile.setTerrain(10, 20, Terrain.SAND);
        assertTrue(tile.parkPlanes(0) > 0);
        assertTrue(tile.isParked());
        assertTrue(undo.undo());
        assertEquals(original, tile.getHeight(10, 20), 0f);
        assertTrue(tile.parkPlanes(0) > 0);
        assertTrue(undo.redo());
        assertEquals(original + 5, tile.getHeight(10, 20), 0f);
        assertEquals(Terrain.SAND, tile.getTerrain(10, 20));
        // Edits after parking go to the current version and can be undone
        tile.parkPlanes(0);
        undo.armSavePoint();
        tile.setHeight(10, 20, original - 3);
        assertEquals(original - 3, tile.getHeight(10, 20), 0f);
        assertTrue(undo.undo());
        assertEquals(original + 5, tile.getHeight(10, 20), 0f);
        final Tile reference = paintedTile(0, 320);
        reference.setHeight(10, 20, original + 5);
        reference.setTerrain(10, 20, Terrain.SAND);
        tile.parkPlanes(0);
        assertSameContent(reference, tile);
    }

    @Test
    public void nibbleAndByteLayersSurviveParkingWithAndWithoutUndo() throws Exception {
        final Tile tile = paintedTile(2, 320), reference = paintedTile(2, 320);
        for (Tile each: new Tile[] {tile, reference}) {
            for (int i = 0; i < 128; i++) {
                each.setLayerValue(org.pepsoft.worldpainter.layers.Resources.INSTANCE, i, 127 - i, i % 16);
            }
        }
        tile.parkPlanes(0);
        assertSameContent(reference, tile);

        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        undo.armSavePoint();
        tile.setLayerValue(org.pepsoft.worldpainter.layers.Resources.INSTANCE, 5, 5, 9);
        tile.setLayerValue(Biome.INSTANCE, 6, 6, 200);
        assertTrue(tile.parkPlanes(0) > 0);
        assertEquals(9, tile.getLayerValue(org.pepsoft.worldpainter.layers.Resources.INSTANCE, 5, 5));
        tile.parkPlanes(0);
        assertTrue(undo.undo());
        assertEquals(reference.getLayerValue(org.pepsoft.worldpainter.layers.Resources.INSTANCE, 5, 5),
                tile.getLayerValue(org.pepsoft.worldpainter.layers.Resources.INSTANCE, 5, 5));
        assertEquals(reference.getLayerValue(Biome.INSTANCE, 6, 6), tile.getLayerValue(Biome.INSTANCE, 6, 6));
        tile.parkPlanes(0);
        // Editing one layer after the undo must leave the other layers and the history intact
        undo.armSavePoint();
        tile.setLayerValue(Biome.INSTANCE, 7, 7, 100);
        tile.parkPlanes(0);
        assertTrue(undo.undo());
        assertSameContent(reference, tile);
        assertTrue(undo.redo());
        assertEquals(100, tile.getLayerValue(Biome.INSTANCE, 7, 7));
    }

    @Test
    public void registeringAnUndoManagerKeepsPlanesParked() throws Exception {
        final Tile tile = paintedTile(4, 320), reference = paintedTile(4, 320);
        tile.parkPlanes(0);
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        assertTrue(tile.isParked());
        undo.armSavePoint();
        tile.setHeight(1, 1, 99.5f);
        tile.setLayerValue(Biome.INSTANCE, 1, 1, 7);
        assertTrue(undo.undo());
        assertSameContent(reference, tile);
        tile.parkPlanes(0);
        tile.unregister();
        assertSameContent(reference, tile);
    }

    @Test
    public void tilesWithHistoryAndLayersArePickedUpAgainAfterReading() throws Exception {
        final Tile tile = paintedTile(6, 320), reference = paintedTile(6, 320);
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        undo.armSavePoint();
        assertTrue(tile.parkPlanes(0) > 0);
        // Reading brings clean copies back into the current history versions, including the layer map
        assertEquals(reference.getLayerValue(Biome.INSTANCE, 9, 9), tile.getLayerValue(Biome.INSTANCE, 9, 9));
        assertEquals(reference.getHeight(9, 9), tile.getHeight(9, 9), 0f);
        assertFalse(tile.isParked());
        // After a short idle period a tile holding only clean copies is parked again, which must not fail on the
        // layer map
        final java.lang.reflect.Field lastAccess = Tile.class.getDeclaredField("lastAccess");
        lastAccess.setAccessible(true);
        lastAccess.setInt(tile, TileStorage.now() - Tile.CLEAN_IDLE_TICKS);
        assertTrue(tile.parkPlanes(Integer.MAX_VALUE) > 0);
        assertTrue(tile.isParked());
        assertSameContent(reference, tile);
    }

    @Test
    public void bitLayerAndSeedReadsLeaveTheTileParked() {
        final Tile tile = paintedTile(5, 320);
        tile.parkPlanes(0);
        assertTrue(tile.getBitLayerValue(Frost.INSTANCE, 3, 120));
        assertNull(tile.getSeeds());
        assertTrue(tile.isParked());
    }

    @Test
    public void bitLayersAreParkedAndComeBackOnTheirOwn() throws Exception {
        final Tile tile = bitLayerTile(), reference = bitLayerTile();
        assertTrue(tile.parkPlanes(0) > 0);
        assertNull("the per block bit layers are parked", bitLayerMap(tile));
        // Reading the list of layers or rendering a bit layer leaves them parked
        assertEquals(reference.getLayers(), tile.getLayers());
        assertTrue(tile.hasLayer(River.INSTANCE));
        assertTrue(tile.containsOneOf(Dirty.INSTANCE));
        final ByteBuffer parked = ByteBuffer.allocate(2048), resident = ByteBuffer.allocate(2048);
        assertTrue(tile.copyCombinedLayerPlane(River.INSTANCE, 1, parked, 0));
        assertTrue(reference.copyCombinedLayerPlane(River.INSTANCE, 1, resident, 0));
        assertArrayEquals(resident.array(), parked.array());
        assertNull(bitLayerMap(tile));
        // Reading a value brings back the bit layers, but not the rest of the tile
        for (int x = 0; x < 128; x++) {
            for (int y = 0; y < 128; y++) {
                assertEquals(reference.getBitLayerValue(River.INSTANCE, x, y), tile.getBitLayerValue(River.INSTANCE, x, y));
                assertEquals(reference.getBitLayerValue(Frost.INSTANCE, x, y), tile.getBitLayerValue(Frost.INSTANCE, x, y));
                assertEquals(reference.getBitLayerValue(Dirty.INSTANCE, x, y), tile.getBitLayerValue(Dirty.INSTANCE, x, y));
            }
        }
        assertNotNull(bitLayerMap(tile));
        assertTrue(tile.isParked());
        // Parking them again after they were only read is free, and they still read the same
        assertTrue(tile.parkPlanes(0) > 0);
        assertNull(bitLayerMap(tile));
        // Edits after parking are kept, and parked in their turn
        tile.setBitLayerValue(River.INSTANCE, 5, 6, true);
        reference.setBitLayerValue(River.INSTANCE, 5, 6, true);
        tile.setBitLayerValue(Frost.INSTANCE, 127, 127, false);
        reference.setBitLayerValue(Frost.INSTANCE, 127, 127, false);
        assertTrue(tile.parkPlanes(0) > 0);
        assertNull(bitLayerMap(tile));
        assertSameContent(reference, tile);
        assertArrayEquals(serialize(reference), serialize(tile));
    }

    @Test
    public void registeringAnUndoManagerKeepsParkedBitLayers() throws Exception {
        final Tile tile = bitLayerTile(), reference = bitLayerTile();
        tile.parkPlanes(0);
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        undo.armSavePoint();
        tile.setBitLayerValue(River.INSTANCE, 7, 8, true);
        assertTrue(tile.getBitLayerValue(River.INSTANCE, 7, 8));
        assertTrue(undo.undo());
        assertEquals(reference.getBitLayerValue(River.INSTANCE, 7, 8), tile.getBitLayerValue(River.INSTANCE, 7, 8));
        tile.unregister();
        assertSameContent(reference, tile);
    }

    @Test
    public void bitLayersWithHistoryAreParkedAndUndone() throws Exception {
        final Tile tile = bitLayerTile(), reference = bitLayerTile(), edited = bitLayerTile();
        edited.setBitLayerValue(River.INSTANCE, 7, 8, true);
        edited.setBitLayerValue(Frost.INSTANCE, 30, 40, true);
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        undo.armSavePoint();
        tile.setBitLayerValue(River.INSTANCE, 7, 8, true);
        tile.setBitLayerValue(Frost.INSTANCE, 30, 40, true);
        assertTrue(tile.parkPlanes(0) > 0);
        assertNull("the bit layers are parked in the history", bitLayerMap(tile));
        // Listing and drawing the layers reads them in place
        assertEquals(edited.getLayers(), tile.getLayers());
        assertTrue(tile.hasLayer(Frost.INSTANCE));
        final ByteBuffer parked = ByteBuffer.allocate(2048), resident = ByteBuffer.allocate(2048);
        assertTrue(tile.copyCombinedLayerPlane(River.INSTANCE, 1, parked, 0));
        assertTrue(edited.copyCombinedLayerPlane(River.INSTANCE, 1, resident, 0));
        assertArrayEquals(resident.array(), parked.array());
        assertNull(bitLayerMap(tile));
        assertTrue(tile.getBitLayerValue(River.INSTANCE, 7, 8));
        assertTrue(tile.parkPlanes(0) > 0);
        assertTrue(undo.undo());
        assertSameContent(reference, tile);
        assertTrue(tile.parkPlanes(0) > 0);
        assertTrue(undo.redo());
        assertSameContent(edited, tile);
        // Edits after parking go to the current version and can be undone
        tile.parkPlanes(0);
        undo.armSavePoint();
        tile.setBitLayerValue(Dirty.INSTANCE, 100, 100, true);
        tile.setBitLayerValue(River.INSTANCE, 7, 8, false);
        assertFalse(tile.getBitLayerValue(River.INSTANCE, 7, 8));
        tile.parkPlanes(0);
        assertTrue(undo.undo());
        assertSameContent(edited, tile);
        assertTrue(undo.undo());
        tile.parkPlanes(0);
        assertSameContent(reference, tile);
        tile.unregister();
        assertSameContent(reference, tile);
    }

    @Test
    @SuppressWarnings("unchecked") // The undo key of the tile, read by reflection
    public void bitLayerHistoryIsKeptParkedAndSnapshotsStayValid() throws Exception {
        final Tile tile = bitLayerTile(), reference = bitLayerTile();
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        final TileSnapshot snapshot = new TileSnapshot(tile, undo.getSnapshot());
        undo.armSavePoint();
        // Read through the snapshot before the tile is parked and edited
        assertEquals(reference.getBitLayerValue(River.INSTANCE, 0, 0), snapshot.getBitLayerValue(River.INSTANCE, 0, 0));
        tile.setBitLayerValue(River.INSTANCE, 0, 0, ! reference.getBitLayerValue(River.INSTANCE, 0, 0));
        final java.lang.reflect.Field key = Tile.class.getDeclaredField("BIT_LAYER_DATA_BUFFER_KEY");
        key.setAccessible(true);
        final Object previous = undo.getSnapshot().getBuffer((org.pepsoft.util.undo.BufferKey<Object>) key.get(tile));
        assertFalse("the editable version is live", TileHistoryStorage.hasParkedCopy(previous));
        assertTrue(tile.parkPlanes(0) > 0);
        assertTrue(undo.undo());
        final Object history = undo.getSnapshot().getBuffer((org.pepsoft.util.undo.BufferKey<Object>) key.get(tile));
        assertTrue("the history version is parked", TileHistoryStorage.hasParkedCopy(history));
        assertTrue(undo.redo());
        for (int x = 0; x < 128; x++) {
            for (int y = 0; y < 128; y++) {
                assertEquals(reference.getBitLayerValue(River.INSTANCE, x, y), snapshot.getBitLayerValue(River.INSTANCE, x, y));
                assertEquals(reference.getBitLayerValue(Dirty.INSTANCE, x, y), snapshot.getBitLayerValue(Dirty.INSTANCE, x, y));
            }
        }
    }

    /** A tile with two per block bit layers, one of them scattered, and a bit per chunk layer. */
    private static Tile bitLayerTile() {
        final Tile tile = paintedTile(4, 320);
        tile.inhibitEvents();
        try {
            for (int x = 0; x < 128; x++) {
                for (int y = 0; y < 128; y++) {
                    tile.setBitLayerValue(River.INSTANCE, x, y, ((x * 7 + y * 13) % 11) == 0);
                    tile.setBitLayerValue(Dirty.INSTANCE, x, y, ((x / 16) + (y / 16)) % 3 == 0);
                }
            }
        } finally {
            tile.releaseEvents();
        }
        return tile;
    }

    /** The resident bit layer map of a tile, which is {@code null} while its bit layers are parked. */
    private static Object bitLayerMap(Tile tile) throws ReflectiveOperationException {
        final java.lang.reflect.Field field = Tile.class.getDeclaredField("bitLayerGrids");
        field.setAccessible(true);
        synchronized (tile) {
            return field.get(tile);
        }
    }

    @Test
    public void bulkReadsLeaveTheTileParked() {
        // As the brush, flood and export transactions read the tiles around the ones they change
        final Tile tile = paintedTile(8, 320), reference = paintedTile(8, 320);
        tile.parkPlanes(0);
        final BulkReads parked = BulkReads.of(tile), resident = BulkReads.of(reference);
        assertTrue(tile.isParked());
        assertArrayEquals(resident.heights, parked.heights, 0f);
        assertArrayEquals(resident.biomes, parked.biomes);
        assertArrayEquals(resident.fluids, parked.fluids);
        assertArrayEquals(resident.flood, parked.flood);
    }

    @Test
    public void wholeTileReadsLeaveTheTileParked() {
        // As the dimension wide statistics and layer queries do, with and without an undo history
        for (boolean history: new boolean[] {false, true}) {
            final Tile tile = paintedTile(10, 320), reference = paintedTile(10, 320);
            if (history) {
                tile.register(new UndoManager(4));
            }
            tile.parkPlanes(0);
            assertEquals(reference.getLowestRawHeight(), tile.getLowestRawHeight());
            assertEquals(reference.getHighestRawHeight(), tile.getHighestRawHeight());
            assertArrayEquals(reference.getRawHeightRange(), tile.getRawHeightRange());
            assertEquals(reference.getAllTerrains(), tile.getAllTerrains());
            assertEquals(reference.getHighestWaterLevel(), tile.getHighestWaterLevel());
            assertTrue(tile.hasLayer(Biome.INSTANCE));
            assertTrue(tile.containsOneOf(Biome.INSTANCE));
            assertFalse(tile.containsOneOf(org.pepsoft.worldpainter.layers.Caves.INSTANCE));
            assertEquals(reference.getLayers(), tile.getLayers());
            // Against the same tile brought back first, as the selection copy used to do
            final Tile restored = paintedTile(10, 320);
            if (history) {
                restored.register(new UndoManager(4));
            }
            restored.parkPlanes(0);
            restored.ensureAllReadable();
            assertEquals(blendOrder(restored), blendOrder(tile));
            assertTrue("history " + history, tile.isParked());
        }
    }

    /** What the selection copy learns about the order of the layers of a tile. */
    private static ByteBuffer blendOrder(Tile tile) {
        final ByteBuffer data = ByteBuffer.allocate(512);
        final org.pepsoft.worldpainter.layers.Layer[] layers = {Biome.INSTANCE, Frost.INSTANCE};
        assertTrue(tile.copySelectionBlendOrder(data, 0, layers, new int[] {3, 3}, new int[] {1, 1}, false));
        return data.rewind();
    }

    private record BulkReads(float[] heights, int[] biomes, byte[] fluids, byte[] flood) {
        static BulkReads of(Tile tile) {
            final float[] heights = new float[40 * 30];
            tile.copyHeightRegion(20, 50, 40, 30, heights, 0, 30);
            final int[] biomes = new int[16 * 16];
            tile.copyLayerValues(Biome.INSTANCE, 32, 48, 16, 16, biomes, 0);
            final ByteBuffer fluids = ByteBuffer.allocate(64 + 16384 * 9);
            tile.copyFluidFlood(fluids, 0, 128, 16384);
            final ByteBuffer flood = ByteBuffer.allocate(64 + 16384 * 4);
            tile.copyHeightFlood(flood);
            return new BulkReads(heights, biomes, fluids.array(), flood.array());
        }
    }

    @Test
    public void tilesReadFromAStreamAreIdleFromTheStart() throws Exception {
        assumeTrue(TileStorage.isParkingOnLoad());
        final Tile reference = paintedTile(6, 320);
        final Tile restored;
        try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(serialize(reference)))) {
            restored = (Tile) in.readObject();
        }
        assertTrue(restored.parkPlanes(1000) > 0);
        assertSameContent(reference, restored);
    }

    @Test
    public void savingADimensionLeavesItsTilesParked() throws Exception {
        // Each tile brings its planes up to date as it is written, and is parked again afterwards
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Surface", 5L,
                TileFactoryFactory.createNoiseTileFactory(5L, Terrain.GRASS, -64, 320, 58, 62, false, true, 20f, 1.0),
                Dimension.Anchor.NORMAL_DETAIL);
        final Tile tile = paintedTile(4, 320), reference = paintedTile(4, 320);
        dimension.addTile(tile);
        tile.parkPlanes(0);
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(dimension);
        }
        assertTrue(tile.isParked());
        final Dimension loaded;
        try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
            loaded = (Dimension) in.readObject();
        }
        assertSameContent(reference, loaded.getTiles().iterator().next());
    }

    @Test
    public void tilesOfALoadedDimensionAreIdleFromTheStart() throws Exception {
        assumeTrue(TileStorage.isParkingOnLoad());
        // Loading a dimension reads its tiles, which must not count as using them
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Surface", 5L,
                TileFactoryFactory.createNoiseTileFactory(5L, Terrain.GRASS, -64, 320, 58, 62, false, true, 20f, 1.0),
                Dimension.Anchor.NORMAL_DETAIL);
        dimension.addTile(paintedTile(3, 320));
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(dimension);
        }
        final Dimension loaded;
        try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
            loaded = (Dimension) in.readObject();
        }
        final Tile tile = loaded.getTiles().iterator().next();
        assertTrue(tile.parkPlanes(1000) > 0);
        assertSameContent(dimension.getTiles().iterator().next(), tile);
    }

    @Test
    public void readingARestoredTileKeepsItsParkedCopy() {
        final Tile tile = paintedTile(7, 320), reference = paintedTile(7, 320);
        tile.parkPlanes(0);
        assertEquals(reference.getHeight(9, 9), tile.getHeight(9, 9), 0f);
        assertEquals(reference.getLayerValue(Biome.INSTANCE, 9, 9), tile.getLayerValue(Biome.INSTANCE, 9, 9));
        final long encoded = ParkedPlane.encodedCount();
        assertEquals(4, tile.parkPlanes(0));
        assertEquals("parking an unmodified tile again encodes nothing", encoded, ParkedPlane.encodedCount());
        assertSameContent(reference, tile);
    }

    @Test
    public void writesAfterARestoreAreParkedAgain() {
        for (boolean undoable: new boolean[] {false, true}) {
            final Tile tile = paintedTile(8, 320), reference = paintedTile(8, 320);
            if (undoable) {
                final UndoManager undo = new UndoManager(8);
                tile.register(undo);
                undo.armSavePoint();
            }
            tile.parkPlanes(0);
            tile.getHeight(0, 0);
            tile.parkPlanes(0);
            tile.getTerrain(0, 0);
            for (Tile each: new Tile[] {tile, reference}) {
                each.setHeight(20, 30, 111.25f);
                each.setWaterLevel(21, 30, 80);
                each.setTerrain(22, 30, Terrain.STONE);
                each.setLayerValue(Biome.INSTANCE, 23, 30, 42);
            }
            final long encoded = ParkedPlane.encodedCount();
            assertEquals(4, tile.parkPlanes(0));
            assertTrue("modified planes are encoded again", ParkedPlane.encodedCount() > encoded);
            assertSameContent(reference, tile);
        }
    }

    @Test
    public void unregisteringAnUndoManagerLeavesParkedTilesParked() throws Exception {
        // As an export does with a temporary undo manager: read the tile, roll back what was written, unregister
        final Tile tile = paintedTile(6, 320), reference = paintedTile(6, 320);
        tile.parkPlanes(0);
        final UndoManager undo = new UndoManager(2);
        tile.register(undo);
        undo.armSavePoint();
        assertEquals(reference.getHeight(5, 6), tile.getHeight(5, 6), 0f);
        tile.setLayerValue(Biome.INSTANCE, 5, 6, 9);
        assertTrue(undo.undo());
        tile.unregister();
        assertTrue(tile.isParked());
        assertSameContent(reference, tile);

        // A tile that was in Java when it was registered stays there
        final Tile resident = paintedTile(7, 320);
        resident.register(new UndoManager(2));
        resident.unregister();
        assertFalse(resident.isParked());
    }

    @Test
    public void registeringAnUndoManagerOnARestoredTileKeepsWrites() throws Exception {
        final Tile tile = paintedTile(9, 320), reference = paintedTile(9, 320);
        tile.parkPlanes(0);
        tile.getHeight(0, 0);
        final UndoManager undo = new UndoManager(8);
        tile.register(undo);
        for (Tile each: new Tile[] {tile, reference}) {
            each.setHeight(40, 41, 12.5f);
            each.setLayerValue(Biome.INSTANCE, 40, 41, 17);
        }
        tile.parkPlanes(0);
        assertSameContent(reference, tile);
    }

    @Test
    public void savingWritesTheSameBytesAndKeepsTheTileParked() throws Exception {
        final Tile tile = paintedTile(3, 320);
        final byte[] expected = serialize(paintedTile(3, 320));
        tile.parkPlanes(0);
        assertArrayEquals(expected, serialize(tile));
        assertTrue(tile.isParked());
        assertArrayEquals(expected, serialize(tile));
    }

    @Test
    public void verticalResizeOfAParkedTileMatchesAnUnparkedOne() throws Exception {
        for (int[] range: new int[][] {{-64, 320}, {0, 256}}) {
            final Tile tile = paintedTile(0, 320), reference = paintedTile(0, 320);
            tile.parkPlanes(0);
            tile.setMinMaxHeight(range[0], range[1], HeightTransform.IDENTITY);
            reference.setMinMaxHeight(range[0], range[1], HeightTransform.IDENTITY);
            assertSameContent(reference, tile);
        }
    }

    @Test
    public void concurrentReadersNeverSeeAParkedTile() throws Exception {
        final Tile tile = paintedTile(0, 320), reference = paintedTile(0, 320);
        final ExecutorService readers = Executors.newFixedThreadPool(4);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(4);
        try {
            for (int t = 0; t < 4; t++) {
                final int seed = t;
                readers.execute(() -> {
                    try {
                        final Random random = new Random(seed);
                        for (int i = 0; i < 20_000; i++) {
                            final int x = random.nextInt(128), y = random.nextInt(128);
                            if (tile.getHeight(x, y) != reference.getHeight(x, y) || tile.getTerrain(x, y) != reference.getTerrain(x, y)
                                    || tile.getWaterLevel(x, y) != reference.getWaterLevel(x, y)) {
                                throw new AssertionError("Cell " + x + "," + y + " differs");
                            }
                        }
                    } catch (Throwable e) {
                        failure.compareAndSet(null, e);
                    } finally {
                        done.countDown();
                    }
                });
            }
            while (! done.await(1, TimeUnit.MILLISECONDS)) {
                tile.parkPlanes(0);
            }
        } finally {
            readers.shutdownNow();
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    public void compactionParksTheTilesOfTrackedDimensions() {
        final HeightMapTileFactory factory = TileFactoryFactory.createNoiseTileFactory(5L, Terrain.GRASS, -64, 320, 58, 62,
                false, true, 20f, 1.0);
        final Dimension dimension = new Dimension(new World2(TestData.PLATFORM, -64, 320), "Surface", 5L, factory,
                Dimension.Anchor.NORMAL_DETAIL);
        final Map<Point, Tile> references = new HashMap<>();
        for (int x = -2; x < 2; x++) {
            for (int y = -1; y < 1; y++) {
                dimension.addTile(factory.createTile(x, y));
                references.put(new Point(x, y), factory.createTile(x, y));
            }
        }
        assertTrue(TileStorage.compact(0) >= dimension.getTileCount());
        for (Tile tile: dimension.getTiles()) {
            assertTrue(tile.isParked());
            assertSameContent(references.get(new Point(tile.getX(), tile.getY())), tile);
        }
    }

    /** A tile with varied heights, a partly painted lake, mixed terrain and some layers. */
    private static Tile paintedTile(int x, int maxHeight) {
        final int minHeight = (maxHeight > 256) ? -64 : 0;
        final Tile tile = new Tile(x, 0, minHeight, maxHeight);
        tile.inhibitEvents();
        try {
            for (int cx = 0; cx < 128; cx++) {
                for (int cy = 0; cy < 128; cy++) {
                    tile.setHeight(cx, cy, 60 + 20 * (float) Math.sin((cx + x * 128) / 15.0) + cy / 7.0f);
                    tile.setWaterLevel(cx, cy, (cx < 30) ? 70 + (cy % 3) : 62);
                    tile.setTerrain(cx, cy, ((cx * 3 + cy) % 7 == 0) ? Terrain.SAND : Terrain.GRASS);
                    tile.setLayerValue(Biome.INSTANCE, cx, cy, (cx / 16 + cy / 16) % 4);
                    tile.setBitLayerValue(Frost.INSTANCE, cx, cy, cy > 100);
                }
            }
        } finally {
            tile.releaseEvents();
        }
        return tile;
    }

    private static void assertSameContent(Tile expected, Tile actual) {
        expected.ensureAllReadable();
        actual.ensureAllReadable();
        assertEquals(expected.getMinHeight(), actual.getMinHeight());
        assertEquals(expected.getMaxHeight(), actual.getMaxHeight());
        assertArrayEquals((expected.lowHeights != null) ? expected.lowHeights.toArray() : null, (actual.lowHeights != null) ? actual.lowHeights.toArray() : null);
        assertArrayEquals((expected.tallHeights != null) ? expected.tallHeights.toArray() : null, (actual.tallHeights != null) ? actual.tallHeights.toArray() : null);
        assertArrayEquals((expected.terrainGrid != null) ? expected.terrainGrid.toArray() : null, (actual.terrainGrid != null) ? actual.terrainGrid.toArray() : null);
        assertArrayEquals((expected.lowWater != null) ? expected.lowWater.toArray() : null, (actual.lowWater != null) ? actual.lowWater.toArray() : null);
        assertArrayEquals((expected.tallWater != null) ? expected.tallWater.toArray() : null, (actual.tallWater != null) ? actual.tallWater.toArray() : null);
        assertEquals(BitLayerContent.of(expected), BitLayerContent.of(actual));
        assertEquals(expected.layerGrids.keySet(), actual.layerGrids.keySet());
        for (Map.Entry<org.pepsoft.worldpainter.layers.Layer, ByteGrid> entry: expected.layerGrids.entrySet()) {
            assertArrayEquals(entry.getValue().toArray(), actual.layerGrids.get(entry.getKey()).toArray());
        }
    }

    @Test
    public void serializedFieldsAreTheDeclaredOnes() {
        // The serialized fields are listed explicitly, so a field added to Tile must be added there too
        final Set<String> declared = new TreeSet<>();
        for (java.lang.reflect.Field field: Tile.class.getDeclaredFields()) {
            final int modifiers = field.getModifiers();
            if (! java.lang.reflect.Modifier.isStatic(modifiers) && ! java.lang.reflect.Modifier.isTransient(modifiers)) {
                declared.add(field.getName());
            }
        }
        final Set<String> serialized = new TreeSet<>();
        for (java.io.ObjectStreamField field: java.io.ObjectStreamClass.lookup(Tile.class).getFields()) {
            serialized.add(field.getName());
        }
        assertEquals(declared, serialized);
    }

    @Test
    public void readingTilesDoesNotKeepTheirPlanes() throws Exception {
        // A stream keeps every shared object it has read; the planes are read unshared, so that a tile parked while
        // the rest of a world is still being read really lets them go
        final java.io.ObjectInputStream in = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(serialize(paintedTile(11, 320))));
        final Tile tile = (Tile) in.readObject();
        final java.lang.ref.WeakReference<IntGrid> heights = new java.lang.ref.WeakReference<>(tile.tallHeights);
        assertNotNull(heights.get());
        tile.parkPlanes(0);
        for (int attempt = 0; (attempt < 50) && (heights.get() != null); attempt++) {
            System.gc();
            Thread.sleep(10);
        }
        assertNull(heights.get());
        in.close();
    }

    private static byte[] serialize(Tile tile) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(tile);
        }
        return bytes.toByteArray();
    }
}
