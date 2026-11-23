package org.pepsoft.worldpainter.nativeapi;

import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.Layer;

import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A <strong>read only</strong> Java facade of the C-compatible {@code WpTileView}
 * contract (defined in Rust in {@code welt-native/welt-core/src/abi/mod.rs}). An
 * instance captures the state of <em>one</em> 128×128 tile in exactly the form
 * the JNI exports pass to the native structure: raw fixed point heights in
 * 1/256ths, {@link org.pepsoft.worldpainter.Terrain} ordinals, raw water levels,
 * bit layers as 64-bit words ({@link java.util.BitSet} layout) and byte layers
 * (nibbles packed as in {@code Tile}).
 *
 * <p><strong>Construction</strong>: from a dimension snapshot
 * ({@code dimension.getSnapshot()} and then the tiles of the
 * {@code DimensionSnapshot}), or directly from a {@link Tile} with
 * {@link #of(Tile)}. Tall tiles (height range > 256, with Java {@code int[]} or
 * {@code short[]} buffers) cannot be represented in v1 and {@link #of(Tile)}
 * rejects them; supporting them requires a new version of the ABI contract.</p>
 *
 * <p><strong>Immutability</strong>: all data is copied on construction (the
 * copy-on-write buffers of the undo manager are never retained) and the
 * internal buffers never leak by reference. The class is thread safe by
 * construction (all state is {@code final}).</p>
 *
 * <p><strong>The facade does NOT call the native library</strong>: the
 * validation is duplicated in plain Java (mirroring
 * {@code WpNative.nativeTileViewCheck}) so that it remains usable when the
 * {@code wp.native.*} switches are off. Marshalling Java arrays to a
 * {@code WpTileView} is the job of the JNI exports, not of this class.</p>
 *
 * <p>The generic {@link #of(Tile)} goes through the public getters of
 * {@code Tile}. For the fast path from an immutable snapshot use
 * {@link org.pepsoft.worldpainter.TileViewSnapshotAdapter#of}, which assembles
 * the view from the buffers in one pass, after which {@link #ofArrays} makes a
 * defensive copy.</p>
 */
public final class TileView {
    /** The side of a tile, in pixels (mirrors {@code Constants.TILE_SIZE}). */
    public static final int TILE_SIZE = 128;

    /** The shift for indexing within a tile (mirrors {@code Constants.TILE_SIZE_BITS}). */
    public static final int TILE_SIZE_BITS = 7;

    /** The mask for coordinates within a tile (mirrors {@code Constants.TILE_SIZE_MASK}). */
    public static final int TILE_SIZE_MASK = TILE_SIZE - 1;

    /** Pixels per tile: 128 × 128 = 16,384. */
    public static final int TILE_PIXELS = TILE_SIZE * TILE_SIZE;

    /** 64-bit words of a bit per pixel layer: 16,384 bits / 64 = 256. */
    public static final int BIT_LAYER_WORDS = TILE_PIXELS / Long.SIZE;

    /** Cells of a bit per 16×16 chunk layer: 8 × 8 = 64. */
    public static final int BIT_PER_CHUNK_LAYER_CELLS = (TILE_SIZE / 16) * (TILE_SIZE / 16);

    /** 64-bit words of a bit per chunk layer: 64 bits / 64 = 1. */
    public static final int BIT_PER_CHUNK_LAYER_WORDS = BIT_PER_CHUNK_LAYER_CELLS / Long.SIZE;

    /** Bytes of a nibble layer: 16,384 pixels / 2 = 8,192. */
    public static final int NIBBLE_LAYER_BYTES = TILE_PIXELS / 2;

    private final int x;
    private final int y;
    private final int minHeight;
    private final int maxHeight;
    private final short[] heights;   // null if absent
    private final byte[] terrain;    // null if absent
    private final byte[] water;      // null if absent
    private final Map<Layer, long[]> bitLayerWords;
    private final Map<Layer, byte[]> byteLayerData;

    private TileView(int x, int y, int minHeight, int maxHeight,
                     short[] heights, byte[] terrain, byte[] water,
                     Map<Layer, long[]> bitLayerWords, Map<Layer, byte[]> byteLayerData) {
        this.x = x;
        this.y = y;
        this.minHeight = minHeight;
        this.maxHeight = maxHeight;
        this.heights = heights;
        this.terrain = terrain;
        this.water = water;
        this.bitLayerWords = Collections.unmodifiableMap(bitLayerWords);
        this.byteLayerData = Collections.unmodifiableMap(byteLayerData);
    }

    /**
     * Build a read only view of a tile by copying its data through the public
     * per pixel getters of {@link Tile}. This is <em>safe but slow</em>
     * (≈ 16,384 × 3 calls): it respects the existing read boundary (per tile
     * synchronisation, copy-on-write buffers never exposed). Snapshot tiles take
     * the bulk path through {@link #ofArrays} instead.
     *
     * @param tile The tile to capture. Its data must be readable; typically it
     *             comes from {@code Dimension.getSnapshot()}.
     * @return A read only view that does not depend on the future state of the
     *     tile.
     * @throws IllegalArgumentException If the tile is tall (height range > 256,
     *     the same rule as {@code Tile}), which v1 cannot represent.
     * @throws NullPointerException If {@code tile} is {@code null}.
     */
    public static TileView of(Tile tile) {
        Objects.requireNonNull(tile, "tile");
        if (tile instanceof org.pepsoft.worldpainter.TileSnapshot) {
            return org.pepsoft.worldpainter.TileViewSnapshotAdapter.of(
                (org.pepsoft.worldpainter.TileSnapshot) tile);
        }
        final int minHeight = tile.getMinHeight();
        final int maxHeight = tile.getMaxHeight();
        // The same rule as the Tile constructor: tall if (maxHeight - minHeight) > 256
        if (maxHeight - minHeight > 256) {
            throw new IllegalArgumentException("Tall tiles are not representable by TileView v1 (height range "
                + (maxHeight - minHeight) + " > 256, tile " + tile.getX() + "," + tile.getY() + ")");
        }
        final short[] heights = new short[TILE_PIXELS];
        final byte[] terrain = new byte[TILE_PIXELS];
        final byte[] water = new byte[TILE_PIXELS];
        for (int py = 0; py < TILE_SIZE; py++) {
            for (int px = 0; px < TILE_SIZE; px++) {
                final int index = px | (py << TILE_SIZE_BITS);
                heights[index] = (short) tile.getRawHeight(px, py);
                terrain[index] = (byte) tile.getTerrain(px, py).ordinal();
                water[index] = (byte) (tile.getWaterLevel(px, py) - minHeight);
            }
        }
        final Map<Layer, long[]> bitLayers = new LinkedHashMap<>();
        final Map<Layer, byte[]> byteLayers = new LinkedHashMap<>();
        for (final Layer layer: tile.getLayers()) {
            switch (layer.getDataSize()) {
                case BIT:
                {
                    final long[] words = new long[BIT_LAYER_WORDS];
                    for (int py = 0; py < TILE_SIZE; py++) {
                        for (int px = 0; px < TILE_SIZE; px++) {
                            if (tile.getBitLayerValue(layer, px, py)) {
                                final int index = px | (py << TILE_SIZE_BITS);
                                words[index >>> 6] |= 1L << index;
                            }
                        }
                    }
                    bitLayers.put(layer, words);
                    break;
                }
                case BIT_PER_CHUNK:
                {
                    final long[] words = new long[BIT_PER_CHUNK_LAYER_WORDS];
                    for (int cy = 0; cy < TILE_SIZE / 16; cy++) {
                        for (int cx = 0; cx < TILE_SIZE / 16; cx++) {
                            // getBitLayerValue takes pixel coordinates: (cx << 4, cy << 4) is in
                            // chunk (cx, cy)
                            if (tile.getBitLayerValue(layer, cx << 4, cy << 4)) {
                                final int cell = cx + cy * (TILE_SIZE / 16);
                                words[cell >>> 6] |= 1L << cell;
                            }
                        }
                    }
                    bitLayers.put(layer, words);
                    break;
                }
                case NIBBLE:
                {
                    final byte[] data = new byte[NIBBLE_LAYER_BYTES];
                    for (int py = 0; py < TILE_SIZE; py++) {
                        for (int px = 0; px < TILE_SIZE; px++) {
                            final int index = px | (py << TILE_SIZE_BITS);
                            final int value = tile.getLayerValue(layer, px, py) & 0x0F;
                            if ((index & 1) == 0) {
                                data[index >>> 1] = (byte) value;
                            } else {
                                data[index >>> 1] |= (byte) (value << 4);
                            }
                        }
                    }
                    byteLayers.put(layer, data);
                    break;
                }
                case BYTE:
                {
                    final byte[] data = new byte[TILE_PIXELS];
                    for (int py = 0; py < TILE_SIZE; py++) {
                        for (int px = 0; px < TILE_SIZE; px++) {
                            data[px | (py << TILE_SIZE_BITS)] = (byte) tile.getLayerValue(layer, px, py);
                        }
                    }
                    byteLayers.put(layer, data);
                    break;
                }
                default:
                    // DataSize.NONE: no data buffer
                    break;
            }
        }
        return new TileView(tile.getX(), tile.getY(), minHeight, maxHeight, heights, terrain, water, bitLayers, byteLayers);
    }

    /**
     * Build a read only view from the raw arrays of a tile. This is the bulk
     * path, for code in the {@code org.pepsoft.worldpainter} package that has
     * access to the {@code protected} buffers of {@code Tile}, such as
     * {@code Dimension.getSnapshot()}. All buffers are <strong>copied
     * defensively</strong>: the view never retains the copy-on-write buffers of
     * the undo manager.
     *
     * @param x The X coordinate of the tile ({@code Tile.getX()}).
     * @param y The Y coordinate of the tile ({@code Tile.getY()}).
     * @param minHeight The minimum height ({@code Tile.getMinHeight()}).
     * @param maxHeight The maximum height ({@code Tile.getMaxHeight()}).
     * @param heights Raw zero based fixed point heights in 1/256ths: exactly
     *                {@link #TILE_PIXELS} entries, or {@code null} if absent.
     * @param terrain {@code Terrain.values()} ordinals: exactly
     *                {@link #TILE_PIXELS} entries, or {@code null}.
     * @param water Raw zero based water levels: exactly {@link #TILE_PIXELS}
     *              entries, or {@code null}.
     * @param bitLayerData The bit layers ({@code Tile.bitLayerData}), or
     *                     {@code null} for none.
     * @param layerData The byte layers ({@code Tile.layerData}), or
     *                  {@code null} for none.
     * @return A validated read only view.
     * @throws IllegalArgumentException If a length or {@code DataSize} does not
     *     follow the {@code WpTileView} contract, or if
     *     {@code maxHeight < minHeight}.
     */
    public static TileView ofArrays(int x, int y, int minHeight, int maxHeight,
                                    short[] heights, byte[] terrain, byte[] water,
                                    Map<Layer, BitSet> bitLayerData, Map<Layer, byte[]> layerData) {
        if (maxHeight < minHeight) {
            throw new IllegalArgumentException("maxHeight " + maxHeight + " < minHeight " + minHeight);
        }
        if ((heights != null) && (heights.length != TILE_PIXELS)) {
            throw new IllegalArgumentException("heights length " + heights.length + " != " + TILE_PIXELS);
        }
        if ((terrain != null) && (terrain.length != TILE_PIXELS)) {
            throw new IllegalArgumentException("terrain length " + terrain.length + " != " + TILE_PIXELS);
        }
        if ((water != null) && (water.length != TILE_PIXELS)) {
            throw new IllegalArgumentException("water length " + water.length + " != " + TILE_PIXELS);
        }
        final Map<Layer, long[]> bitLayers = new LinkedHashMap<>();
        if (bitLayerData != null) {
            for (final Map.Entry<Layer, BitSet> entry: bitLayerData.entrySet()) {
                final Layer layer = Objects.requireNonNull(entry.getKey(), "bit layer");
                final int wordCount;
                switch (layer.getDataSize()) {
                    case BIT: wordCount = BIT_LAYER_WORDS; break;
                    case BIT_PER_CHUNK: wordCount = BIT_PER_CHUNK_LAYER_WORDS; break;
                    default: throw new IllegalArgumentException(layer + ": not a bit sized layer");
                }
                bitLayers.put(layer, toPaddedWords(Objects.requireNonNull(entry.getValue(), "bitSet"), wordCount));
            }
        }
        final Map<Layer, byte[]> byteLayers = new LinkedHashMap<>();
        if (layerData != null) {
            for (final Map.Entry<Layer, byte[]> entry: layerData.entrySet()) {
                final Layer layer = Objects.requireNonNull(entry.getKey(), "byte layer");
                final byte[] buffer = Objects.requireNonNull(entry.getValue(), "layer buffer");
                final int expectedLength;
                switch (layer.getDataSize()) {
                    case BYTE: expectedLength = TILE_PIXELS; break;
                    case NIBBLE: expectedLength = NIBBLE_LAYER_BYTES; break;
                    default: throw new IllegalArgumentException(layer + ": not a byte sized layer");
                }
                if (buffer.length != expectedLength) {
                    throw new IllegalArgumentException(layer + ": buffer length " + buffer.length + " != " + expectedLength);
                }
                byteLayers.put(layer, buffer.clone());
            }
        }
        return new TileView(x, y, minHeight, maxHeight,
            (heights == null) ? null : heights.clone(),
            (terrain == null) ? null : terrain.clone(),
            (water == null) ? null : water.clone(),
            bitLayers, byteLayers);
    }

    /** Convert a {@link BitSet} to 64-bit words, padded to the exact number required. */
    private static long[] toPaddedWords(BitSet bitSet, int wordCount) {
        final long[] raw = bitSet.toLongArray(); // Bit n is bit (n % 64) of word (n / 64)
        if (raw.length > wordCount) {
            throw new IllegalArgumentException("BitSet too large: " + raw.length + " words > " + wordCount);
        }
        final long[] words = new long[wordCount];
        System.arraycopy(raw, 0, words, 0, raw.length);
        return words;
    }

    /** The X coordinate of the tile in the grid ({@code Tile.getX()}). */
    public int getX() {
        return x;
    }

    /** The Y coordinate of the tile in the grid ({@code Tile.getY()}). */
    public int getY() {
        return y;
    }

    /** The minimum height ({@code Tile.getMinHeight()}). */
    public int getMinHeight() {
        return minHeight;
    }

    /** The maximum height ({@code Tile.getMaxHeight()}). */
    public int getMaxHeight() {
        return maxHeight;
    }

    /**
     * The length of the height buffer, in entries: 0 (absent) or
     * {@link #TILE_PIXELS}.
     */
    public int heightsLen() {
        return (heights == null) ? 0 : heights.length;
    }

    /** The length of the terrain buffer: 0 (absent) or {@link #TILE_PIXELS}. */
    public int terrainLen() {
        return (terrain == null) ? 0 : terrain.length;
    }

    /** The length of the water level buffer: 0 (absent) or {@link #TILE_PIXELS}. */
    public int waterLen() {
        return (water == null) ? 0 : water.length;
    }

    /**
     * The bit layers of the tile, as 64-bit words ready for the ABI.
     *
     * @return An unmodifiable map of layers to words ({@link #BIT_LAYER_WORDS}
     *     per bit layer, {@link #BIT_PER_CHUNK_LAYER_WORDS} per bit per chunk
     *     layer).
     */
    public Map<Layer, long[]> getBitLayerWords() {
        return bitLayerWords;
    }

    /**
     * The byte layers of the tile.
     *
     * @return An unmodifiable map of layers to data ({@link #TILE_PIXELS} bytes
     *     per BYTE layer, {@link #NIBBLE_LAYER_BYTES} per NIBBLE layer).
     */
    public Map<Layer, byte[]> getByteLayerData() {
        return byteLayerData;
    }

    /** The raw zero based fixed point height in 1/256ths of local pixel {@code (x, y)}. */
    public int getRawHeight(int x, int y) {
        return heights[tileIndex(x, y)] & 0xFFFF;
    }

    /** The {@code Terrain.values()} ordinal of local pixel {@code (x, y)}. */
    public int getTerrainOrdinal(int x, int y) {
        return terrain[tileIndex(x, y)] & 0xFF;
    }

    /** The raw zero based water level of local pixel {@code (x, y)}. */
    public int getRawWaterLevel(int x, int y) {
        return water[tileIndex(x, y)] & 0xFF;
    }

    /**
     * The Java counterpart of {@code WpNative.nativeTileViewCheck}: a buffer
     * length is valid if it is {@code 0} (data absent) or a positive multiple
     * of {@link #TILE_PIXELS}. Negative lengths are rejected.
     */
    public static boolean isValidLength(int len) {
        return (len >= 0) && (len % TILE_PIXELS == 0);
    }

    /**
     * Whether the three main lengths follow the native contract, as
     * {@code WpNative.nativeTileViewCheck(heightsLen(), terrainLen(),
     * waterLen()) == WpNative.WELT_ERROR_OK} would. Always true for a
     * constructed instance; it exists for defence in depth at the JNI boundary
     * and for parity tests.
     */
    public boolean isValid() {
        return isValidLength(heightsLen()) && isValidLength(terrainLen()) && isValidLength(waterLen());
    }

    private static int tileIndex(int x, int y) {
        if (((x & ~TILE_SIZE_MASK) != 0) || ((y & ~TILE_SIZE_MASK) != 0)) {
            throw new IndexOutOfBoundsException("(" + x + ", " + y + ") not within tile [0, " + TILE_SIZE + ")");
        }
        return x | (y << TILE_SIZE_BITS);
    }

    @Override
    public String toString() {
        return "TileView[x=" + x + ",y=" + y + ",minHeight=" + minHeight + ",maxHeight=" + maxHeight
            + ",heights=" + heightsLen() + ",terrain=" + terrainLen() + ",water=" + waterLen()
            + ",bitLayers=" + bitLayerWords.size() + ",byteLayers=" + byteLayerData.size() + "]";
    }
}
