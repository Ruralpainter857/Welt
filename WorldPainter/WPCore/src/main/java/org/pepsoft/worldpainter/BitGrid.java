package org.pepsoft.worldpainter;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.Objects;

/**
 * The values of a bit layer of a tile in native memory: one bit per block column ({@link #CELLS} bits), or one per
 * chunk ({@link #CHUNKS} bits), in the layout of a {@link BitSet}: bit {@code i} is bit {@code i % 64} of the little
 * endian 64 bit word {@code i / 64}, so that the bytes in memory are those of {@link BitSet#toByteArray()}.
 *
 * <p>It offers the operations of a {@link BitSet} that tiles use, with the same meaning, except that it does not grow:
 * reading a bit beyond its capacity gives {@code false}, and setting one has no effect. Such a bit lies outside the
 * tile or its chunks, where a bit set kept it without any reader ever seeing it. Like a {@code BitSet}, it is not
 * thread safe; its owner guards it.
 */
final class BitGrid extends NativeGrid implements org.pepsoft.util.undo.Cloneable<BitGrid> {
    private BitGrid(int capacity) {
        super(capacity / 8, true);
        this.capacity = capacity;
    }

    private BitGrid(BitGrid source) {
        super(source);
        capacity = source.capacity;
    }

    /** A new grid of {@code capacity} bits ({@link #CELLS} or {@link #CHUNKS}), all clear. */
    static BitGrid zeroed(int capacity) {
        if ((capacity != CELLS) && (capacity != CHUNKS)) {
            throw new IllegalArgumentException("A bit grid has " + CELLS + " or " + CHUNKS + " bits, not " + capacity);
        }
        return new BitGrid(capacity);
    }

    /** A new grid of {@code capacity} bits with the bits of {@code bits}, none of which may lie beyond it. */
    static BitGrid of(BitSet bits, int capacity) {
        if (bits.length() > capacity) {
            throw new IllegalArgumentException("Bit " + (bits.length() - 1) + " lies beyond a grid of " + capacity + " bits");
        }
        final BitGrid grid = zeroed(capacity);
        final long[] words = bits.toLongArray();
        for (int word = 0; word < words.length; word++) {
            UNSAFE.putLong(grid.address + ((long) word << 3), words[word]);
        }
        Reference.reachabilityFence(grid);
        return grid;
    }

    /** The number of bits. */
    int capacity() {
        return capacity;
    }

    /** Whether bit {@code index} is set; {@code false} beyond the capacity, as for a {@link BitSet}. */
    boolean get(int index) {
        if (index < 0) {
            throw new IndexOutOfBoundsException("index < 0: " + index);
        } else if (index >= capacity) {
            return false;
        }
        try {
            return (word(index >> 6) & (1L << index)) != 0;
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void set(int index) {
        set(index, true);
    }

    void clear(int index) {
        set(index, false);
    }

    void set(int index, boolean value) {
        if (index < 0) {
            throw new IndexOutOfBoundsException("index < 0: " + index);
        } else if (index >= capacity) {
            // Outside the plane (see the class documentation)
            return;
        }
        final long at = address + ((long) (index >> 6) << 3);
        final long word = UNSAFE.getLong(at);
        UNSAFE.putLong(at, value ? (word | (1L << index)) : (word & ~(1L << index)));
        Reference.reachabilityFence(this);
    }

    /** Set the bits from {@code from} (inclusive) to {@code to} (exclusive); those beyond the capacity have no effect. */
    void set(int from, int to) {
        if ((from < 0) || (from > to)) {
            throw new IndexOutOfBoundsException("Range " + from + " to " + to);
        }
        to = Math.min(to, capacity);
        for (int index = from; index < to; index++) {
            if (((index & 63) == 0) && (index + 64 <= to)) {
                UNSAFE.putLong(address + ((long) (index >> 6) << 3), -1L);
                index += 63;
            } else {
                final long at = address + ((long) (index >> 6) << 3);
                UNSAFE.putLong(at, UNSAFE.getLong(at) | (1L << index));
            }
        }
        Reference.reachabilityFence(this);
    }

    /** Clear all bits. */
    void clear() {
        UNSAFE.setMemory(address, capacity / 8, (byte) 0);
        Reference.reachabilityFence(this);
    }

    boolean isEmpty() {
        return nextSetBit(0) < 0;
    }

    /** The first set bit at or after {@code from}, or -1 if there is none. */
    int nextSetBit(int from) {
        if (from < 0) {
            throw new IndexOutOfBoundsException("from < 0: " + from);
        }
        try {
            final int words = capacity >> 6;
            int word = from >> 6;
            if (word >= words) {
                return -1;
            }
            long bits = word(word) & (-1L << from);
            while (true) {
                if (bits != 0) {
                    return (word << 6) + Long.numberOfTrailingZeros(bits);
                } else if (++word == words) {
                    return -1;
                }
                bits = word(word);
            }
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    /** One more than the highest set bit, or 0 if none is set. */
    int length() {
        try {
            for (int word = (capacity >> 6) - 1; word >= 0; word--) {
                final long bits = word(word);
                if (bits != 0) {
                    return (word << 6) + 64 - Long.numberOfLeadingZeros(bits);
                }
            }
            return 0;
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    /** The number of set bits. */
    int cardinality() {
        int count = 0;
        for (int word = 0; word < (capacity >> 6); word++) {
            count += Long.bitCount(word(word));
        }
        Reference.reachabilityFence(this);
        return count;
    }

    /** A new grid with the same bits. */
    BitGrid duplicate() {
        return new BitGrid(this);
    }

    /** A copy, for the undo manager when it keeps whole buffers (see {@link TileHistoryStorage#ENABLED}). */
    @Override
    public BitGrid clone() {
        return duplicate();
    }

    /** Whether both grids have the same capacity and bits. */
    boolean contentEquals(BitGrid other) {
        return sameBytes(other);
    }

    /** The bits as a new {@link BitSet}. */
    BitSet toBitSet() {
        final long[] words = new long[capacity >> 6];
        for (int word = 0; word < words.length; word++) {
            words[word] = word(word);
        }
        Reference.reachabilityFence(this);
        return BitSet.valueOf(words);
    }

    /**
     * Copy the {@code capacity / 8} bytes of the grid into a buffer at {@code offset}, regardless of its position, as
     * {@link BitSet#toByteArray()} would give them.
     */
    void copyTo(ByteBuffer buffer, int offset) {
        final int bytes = capacity / 8;
        Objects.checkFromIndexSize(offset, bytes, buffer.limit());
        final long target = directAddress(buffer, 1, buffer.limit());
        if (target != 0) {
            UNSAFE.copyMemory(address, target + offset, bytes);
        } else {
            for (int i = 0; i < bytes; i++) {
                buffer.put(offset + i, UNSAFE.getByte(address + i));
            }
        }
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    /** Copy the {@code capacity / 8} bytes of the grid from a buffer at {@code offset}, regardless of its position. */
    void copyFrom(ByteBuffer buffer, int offset) {
        final int bytes = capacity / 8;
        Objects.checkFromIndexSize(offset, bytes, buffer.limit());
        final long source = directAddress(buffer, 1, buffer.limit());
        if (source != 0) {
            UNSAFE.copyMemory(source + offset, address, bytes);
        } else {
            for (int i = 0; i < bytes; i++) {
                UNSAFE.putByte(address + i, buffer.get(offset + i));
            }
        }
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    /** Word {@code word} of the bits; the caller keeps the grid reachable. */
    private long word(int word) {
        return UNSAFE.getLong(address + ((long) word << 3));
    }

    private final int capacity;

    /** The number of bits of a layer with one bit per block column. */
    static final int CELLS = NativeGrid.CELLS;
    /** The number of bits of a layer with one bit per chunk. */
    static final int CHUNKS = 64;

    static {
        if (java.nio.ByteOrder.nativeOrder() != java.nio.ByteOrder.LITTLE_ENDIAN) {
            throw new ExceptionInInitializerError("Bit grids assume a little endian platform");
        }
    }
}
