package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.nativeapi.NativeTileStore;

import java.lang.ref.Cleaner;
import java.util.concurrent.atomic.LongAdder;

/**
 * One tile plane ({@code byte[]}, {@code short[]} or {@code int[]} of one value per cell, or a {@code byte[]} of two
 * nibbles per byte, or the same in a {@link NativeGrid}) held in compact native storage while its tile is idle.
 *
 * <p>An owner that only reads a restored plane can keep the parked copy (see {@link #copy()}) and park the plane again
 * for free as long as it has not been modified. The native memory is released by {@link #release()} or
 * {@link #restore()}, or, should the owner be discarded while still holding the plane, when this object becomes
 * unreachable.
 *
 * <p>Instances are not thread safe; their owners guard them with their own lock.
 */
final class ParkedPlane {
    private ParkedPlane(Kind kind, long handle) {
        this.kind = kind;
        this.handle = new Handle(handle);
        cleanable = CLEANER.register(this, this.handle);
    }

    /**
     * Store a copy of {@code array} natively.
     *
     * @return The parked plane, or {@code null} if the array is not a complete plane or native storage is unavailable,
     * in which case the caller keeps the array.
     */
    static ParkedPlane park(Object array) {
        final long handle;
        final Kind kind;
        if ((array instanceof byte[] nibbles) && (nibbles.length == NativeTileStore.CELLS / 2)) {
            handle = NativeTileStore.store(unpackNibbles(nibbles));
            kind = Kind.NIBBLES;
        } else if (array instanceof byte[] bytes) {
            handle = NativeTileStore.store(bytes);
            kind = Kind.BYTES;
        } else if (array instanceof short[] shorts) {
            handle = NativeTileStore.store(shorts);
            kind = Kind.SHORTS;
        } else if (array instanceof int[] ints) {
            handle = NativeTileStore.store(ints);
            kind = Kind.INTS;
        } else if (array instanceof IntGrid grid) {
            handle = NativeTileStore.store(grid.toArray());
            kind = Kind.GRID;
        } else if (array instanceof ShortGrid grid) {
            handle = NativeTileStore.store(grid.toArray());
            kind = Kind.SHORT_GRID;
        } else if ((array instanceof ByteGrid grid) && (grid.length() == ByteGrid.PACKED)) {
            handle = NativeTileStore.store(unpackNibbles(grid.toArray()));
            kind = Kind.NIBBLE_GRID;
        } else if (array instanceof ByteGrid grid) {
            handle = NativeTileStore.store(grid.toArray());
            kind = Kind.BYTE_GRID;
        } else {
            return null;
        }
        if (handle == 0) {
            return null;
        }
        ENCODED.increment();
        return new ParkedPlane(kind, handle);
    }

    /**
     * Decode the plane into a new array and release the native storage.
     *
     * @throws IllegalStateException If the plane was already released or could not be decoded.
     */
    Object restore() {
        final Object array = copy();
        release();
        return array;
    }

    /**
     * Decode the plane into a new array, keeping the native storage.
     *
     * @throws IllegalStateException If the plane was already released or could not be decoded.
     */
    Object copy() {
        final long address = handle.address;
        if (address == 0) {
            throw new IllegalStateException("Plane already released");
        }
        final Object array;
        final boolean loaded;
        switch (kind) {
            case BYTES, NIBBLES, BYTE_GRID, NIBBLE_GRID -> {
                final byte[] bytes = new byte[NativeTileStore.CELLS];
                loaded = NativeTileStore.load(address, bytes);
                array = switch (kind) {
                    case NIBBLES -> packNibbles(bytes);
                    case BYTE_GRID -> ByteGrid.of(bytes);
                    case NIBBLE_GRID -> ByteGrid.of(packNibbles(bytes, DECODED_NIBBLES.get()));
                    default -> bytes;
                };
            }
            case SHORTS, SHORT_GRID -> {
                final short[] shorts = new short[NativeTileStore.CELLS];
                loaded = NativeTileStore.load(address, shorts);
                array = (kind == Kind.SHORT_GRID) ? ShortGrid.of(shorts) : shorts;
            }
            default -> {
                final int[] ints = new int[NativeTileStore.CELLS];
                loaded = NativeTileStore.load(address, ints);
                array = (kind == Kind.GRID) ? IntGrid.of(ints) : ints;
            }
        }
        if (! loaded) {
            throw new IllegalStateException("Parked tile plane could not be decoded");
        }
        return array;
    }

    /**
     * The cells of the plane for reading only, decoded into an array that belongs to the current thread. The thread
     * keeps the last {@value #PEEK_CACHE} planes it decoded, so peeking at the same plane again costs nothing, and the
     * arrays are reused for later planes. The result must therefore not be modified, nor used after peeking at more
     * than {@value #PEEK_CACHE} other planes.
     *
     * @throws IllegalStateException If the plane was already released or could not be decoded.
     */
    Object peek() {
        final Peeked[] cache = PEEKED.get();
        for (int i = 0; i < cache.length; i++) {
            final Peeked entry = cache[i];
            if ((entry != null) && (entry.plane == this)) {
                if (i > 0) {
                    // Move it to the front, so that the least recently used entry is the one replaced
                    System.arraycopy(cache, 0, cache, 1, i);
                    cache[0] = entry;
                }
                return entry.cells;
            }
        }
        final long address = handle.address;
        if (address == 0) {
            throw new IllegalStateException("Plane already released");
        }
        final Peeked oldest = cache[cache.length - 1];
        Object cells = ((oldest != null) && (oldest.kind == kind)) ? oldest.cells : null;
        Object decoded = (kind == Kind.NIBBLES) ? ((oldest != null) ? oldest.unpacked : null) : cells;
        final boolean loaded;
        switch (kind) {
            case BYTES, NIBBLES -> {
                if (decoded == null) {
                    decoded = new byte[NativeTileStore.CELLS];
                }
                loaded = NativeTileStore.load(address, (byte[]) decoded);
                if (kind == Kind.NIBBLES) {
                    cells = packNibbles((byte[]) decoded, (byte[]) cells);
                } else {
                    cells = decoded;
                }
            }
            case SHORTS -> {
                cells = (cells != null) ? cells : new short[NativeTileStore.CELLS];
                loaded = NativeTileStore.load(address, (short[]) cells);
            }
            case BYTE_GRID -> {
                final byte[] bytes = DECODED_BYTES.get();
                loaded = NativeTileStore.load(address, bytes);
                final ByteGrid grid = (cells != null) ? (ByteGrid) cells : ByteGrid.zeroed();
                grid.copyFrom(bytes);
                cells = grid;
            }
            case NIBBLE_GRID -> {
                final byte[] bytes = DECODED_BYTES.get();
                loaded = NativeTileStore.load(address, bytes);
                final ByteGrid grid = (cells != null) ? (ByteGrid) cells : ByteGrid.zeroed(ByteGrid.PACKED);
                grid.copyFrom(packNibbles(bytes, DECODED_NIBBLES.get()));
                cells = grid;
            }
            case SHORT_GRID -> {
                final short[] shorts = DECODED_SHORTS.get();
                loaded = NativeTileStore.load(address, shorts);
                final ShortGrid grid = (cells != null) ? (ShortGrid) cells : ShortGrid.zeroed();
                grid.copyFrom(shorts);
                cells = grid;
            }
            case GRID -> {
                final int[] ints = DECODED.get();
                loaded = NativeTileStore.load(address, ints);
                final IntGrid grid = (cells != null) ? (IntGrid) cells : IntGrid.zeroed();
                grid.copyFrom(ints);
                cells = grid;
            }
            default -> {
                cells = (cells != null) ? cells : new int[NativeTileStore.CELLS];
                loaded = NativeTileStore.load(address, (int[]) cells);
            }
        }
        if (! loaded) {
            throw new IllegalStateException("Parked tile plane could not be decoded");
        }
        System.arraycopy(cache, 0, cache, 1, cache.length - 1);
        cache[0] = new Peeked(this, kind, cells, (kind == Kind.NIBBLES) ? decoded : null);
        PEEKS.increment();
        return cells;
    }

    /**
     * The cell at {@code x}, {@code y} if it lies along an edge of a plane of two or four byte cells, which is read
     * without decoding the plane, as an unsigned value for two byte cells. The thread keeps the last edge it read, so
     * reading more cells of the same edge costs next to nothing.
     *
     * @return The cell, or {@link Long#MIN_VALUE} if it cannot be read this way, in which case {@link #peek()} can.
     */
    long edgeCell(int x, int y) {
        if ((kind == Kind.BYTES) || (kind == Kind.NIBBLES) || (kind == Kind.BYTE_GRID) || (kind == Kind.NIBBLE_GRID)
                || (handle.address == 0)) {
            return Long.MIN_VALUE;
        }
        final int edge, position;
        if (y == 0) {
            edge = 0;
            position = x;
        } else if (y == 127) {
            edge = 1;
            position = x;
        } else if (x == 0) {
            edge = 2;
            position = y;
        } else if (x == 127) {
            edge = 3;
            position = y;
        } else {
            return Long.MIN_VALUE;
        }
        final LastEdge last = LAST_EDGE.get();
        if ((last.plane != this) || (last.edge != edge)) {
            if (! NativeTileStore.loadEdge(handle.address, edge, last.cells)) {
                last.plane = null;
                return Long.MIN_VALUE;
            }
            last.plane = this;
            last.edge = edge;
            EDGE_READS.increment();
        }
        return last.cells[position];
    }

    /** The number of edges read by {@link #edgeCell(int, int)}, for tests and diagnostics. */
    static long edgeReadCount() {
        return EDGE_READS.sum();
    }

    /** The number of planes decoded by {@link #peek()}, for tests and diagnostics. */
    static long peekCount() {
        return PEEKS.sum();
    }

    /** Free the native storage. Further calls have no effect. */
    void release() {
        cleanable.clean();
    }

    /** The number of planes encoded so far, for diagnostics. */
    static long encodedCount() {
        return ENCODED.sum();
    }

    /** The size of the native storage in bytes. */
    int encodedSize() {
        return NativeTileStore.encodedSize(handle.address);
    }

    /** One cell per byte; the low nibble holds the even cell, as in the tile layer buffers. */
    private static byte[] unpackNibbles(byte[] packed) {
        final byte[] cells = new byte[packed.length * 2];
        for (int i = 0; i < packed.length; i++) {
            cells[i * 2] = (byte) (packed[i] & 0x0f);
            cells[i * 2 + 1] = (byte) ((packed[i] >> 4) & 0x0f);
        }
        return cells;
    }

    private static byte[] packNibbles(byte[] cells) {
        return packNibbles(cells, null);
    }

    private static byte[] packNibbles(byte[] cells, byte[] reuse) {
        final byte[] packed = ((reuse != null) && (reuse.length == cells.length / 2)) ? reuse : new byte[cells.length / 2];
        for (int i = 0; i < packed.length; i++) {
            packed[i] = (byte) ((cells[i * 2] & 0x0f) | (cells[i * 2 + 1] << 4));
        }
        return packed;
    }

    private final Kind kind;
    private final Handle handle;
    private final Cleaner.Cleanable cleanable;

    private static final Cleaner CLEANER = Cleaner.create();
    private static final int PEEK_CACHE = 8;
    private static final ThreadLocal<Peeked[]> PEEKED = ThreadLocal.withInitial(() -> new Peeked[PEEK_CACHE]);
    private static final java.util.concurrent.atomic.LongAdder PEEKS = new java.util.concurrent.atomic.LongAdder();
    private static final LongAdder EDGE_READS = new LongAdder();
    /** The array into which each thread decodes a plane it peeks at for an {@link IntGrid}. */
    private static final ThreadLocal<int[]> DECODED = ThreadLocal.withInitial(() -> new int[NativeTileStore.CELLS]);
    private static final ThreadLocal<short[]> DECODED_SHORTS = ThreadLocal.withInitial(() -> new short[NativeTileStore.CELLS]);
    private static final ThreadLocal<byte[]> DECODED_BYTES = ThreadLocal.withInitial(() -> new byte[NativeTileStore.CELLS]);
    private static final ThreadLocal<byte[]> DECODED_NIBBLES = ThreadLocal.withInitial(() -> new byte[NativeTileStore.CELLS / 2]);
    private static final ThreadLocal<LastEdge> LAST_EDGE = ThreadLocal.withInitial(LastEdge::new);

    /**
     * The last edge a thread read with {@link #edgeCell(int, int)}. It refers to the plane only while the plane is in
     * use, as the thread reads the next edge of another plane soon after.
     */
    private static final class LastEdge {
        ParkedPlane plane;
        int edge;
        final int[] cells = new int[128];
    }

    /** A plane decoded by {@link #peek()}, with the unpacked cells of a nibble plane for reuse. */
    private record Peeked(ParkedPlane plane, Kind kind, Object cells, Object unpacked) {}
    private static final LongAdder ENCODED = new LongAdder();

    /**
     * The type of the cells: {@code byte[]}, nibbles in a {@code byte[]}, {@code short[]}, {@code int[]}, an
     * {@link IntGrid}, a {@link ShortGrid}, a {@link ByteGrid}, or nibbles in a packed {@link ByteGrid}.
     */
    private enum Kind { BYTES, NIBBLES, SHORTS, INTS, GRID, SHORT_GRID, BYTE_GRID, NIBBLE_GRID }

    /** Whether the plane was parked from a {@link NativeGrid}, and is given back as one. */
    boolean isGrid() {
        return (kind == Kind.GRID) || (kind == Kind.SHORT_GRID) || (kind == Kind.BYTE_GRID) || (kind == Kind.NIBBLE_GRID);
    }

    /** The cleaning action; it must not refer to the {@link ParkedPlane} itself. */
    private static final class Handle implements Runnable {
        Handle(long address) {
            this.address = address;
        }

        @Override
        public synchronized void run() {
            NativeTileStore.release(address);
            address = 0;
        }

        private volatile long address;
    }
}
