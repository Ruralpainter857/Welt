package org.pepsoft.worldpainter;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * A {@link NativeGrid} of one byte cells, such as the terrain of a tile. Like a {@code byte[]}, it holds signed values;
 * callers that store unsigned ones mask them as they would with the array.
 *
 * <p>A grid may also be packed: half as long, with the two nibbles of each byte holding two cells, which is how the
 * values of nibble layers are kept. Its elements are then the bytes rather than the cells; {@link #length()} tells
 * which.
 */
final class ByteGrid extends NativeGrid implements org.pepsoft.util.undo.Cloneable<ByteGrid> {
    private ByteGrid(int length, boolean zero) {
        super(length, zero);
        this.length = length;
        mask = length - 1;
    }

    private ByteGrid(ByteGrid source) {
        super(source);
        length = source.length;
        mask = source.mask;
    }

    /** A new grid with all cells zero. */
    static ByteGrid zeroed() {
        return new ByteGrid(CELLS, true);
    }

    /** A new grid of {@code length} elements ({@link #CELLS}, or {@link #PACKED} for nibbles), all zero. */
    static ByteGrid zeroed(int length) {
        return new ByteGrid(checkLength(length), true);
    }

    /** A new grid holding a copy of {@code cells}, which must have {@link #CELLS} or {@link #PACKED} elements. */
    static ByteGrid of(byte[] cells) {
        final ByteGrid grid = new ByteGrid(checkLength(cells.length), false);
        grid.copyFrom(cells);
        return grid;
    }

    /** A new grid with every cell set to {@code value}. */
    static ByteGrid filled(byte value) {
        return filled(CELLS, value);
    }

    /** A new grid of {@code length} elements ({@link #CELLS}, or {@link #PACKED} for nibbles), all {@code value}. */
    static ByteGrid filled(int length, byte value) {
        final ByteGrid grid = new ByteGrid(checkLength(length), false);
        grid.fill(value);
        return grid;
    }

    /** The number of elements: {@link #CELLS}, or {@link #PACKED} for a grid of nibbles. */
    int length() {
        return length;
    }

    byte get(int index) {
        try {
            return UNSAFE.getByte(address + (index & mask));
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void set(int index, byte value) {
        try {
            UNSAFE.putByte(address + (index & mask), value);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    /** The value of a cell of a packed grid; the low nibble of each byte holds the even cell. */
    int nibble(int cell) {
        return (get(cell >> 1) >> ((cell & 1) << 2)) & 0x0f;
    }

    /** Set the value, from 0 to 15, of a cell of a packed grid. */
    void setNibble(int cell, int value) {
        final int index = cell >> 1, shift = (cell & 1) << 2;
        set(index, (byte) ((get(index) & ~(0x0f << shift)) | ((value & 0x0f) << shift)));
    }

    void fill(byte value) {
        UNSAFE.setMemory(address, length, value);
        Reference.reachabilityFence(this);
    }

    /** Whether every element holds {@code value}. */
    boolean isUniform(byte value) {
        boolean uniform = true;
        for (int i = 0; uniform && (i < length); i++) {
            uniform = UNSAFE.getByte(address + i) == value;
        }
        Reference.reachabilityFence(this);
        return uniform;
    }

    /** A new grid with the same elements. */
    ByteGrid duplicate() {
        return new ByteGrid(this);
    }

    /** A copy, for the undo manager when it keeps whole buffers (see {@link TileHistoryStorage#ENABLED}). */
    @Override
    public ByteGrid clone() {
        return duplicate();
    }

    /** Whether both grids have the same length and elements. */
    boolean contentEquals(ByteGrid other) {
        return sameBytes(other);
    }

    /** The elements as a new array. */
    byte[] toArray() {
        final byte[] cells = new byte[length];
        copyTo(cells);
        return cells;
    }

    /** Copy the elements into {@code cells}, which must have room for {@link #length()} of them. */
    void copyTo(byte[] cells) {
        Objects.checkFromIndexSize(0, length, cells.length);
        UNSAFE.copyMemory(null, address, cells, BYTE_ARRAY_BASE, length);
        Reference.reachabilityFence(this);
    }

    /** Copy the first {@link #length()} elements of {@code cells} into this grid. */
    void copyFrom(byte[] cells) {
        copyFrom(cells, 0);
    }

    /** Copy {@link #length()} elements of {@code cells}, from index {@code offset}, into this grid. */
    void copyFrom(byte[] cells, int offset) {
        Objects.checkFromIndexSize(offset, length, cells.length);
        UNSAFE.copyMemory(cells, BYTE_ARRAY_BASE + offset, null, address, length);
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the elements into a buffer, from its index 0 and regardless of its position and limit; the buffer must have
     * room for all of them. A direct buffer takes them in one copy.
     */
    void copyTo(ByteBuffer buffer) {
        Objects.checkFromIndexSize(0, length, buffer.capacity());
        final long target = directAddress(buffer, 1);
        if (target != 0) {
            UNSAFE.copyMemory(address, target, length);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < length; i++) {
                buffer.put(i, UNSAFE.getByte(address + i));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the elements from a buffer, from its index 0 and regardless of its position and limit; the buffer must hold
     * all of them. A direct buffer gives them in one copy.
     */
    void copyFrom(ByteBuffer buffer) {
        Objects.checkFromIndexSize(0, length, buffer.capacity());
        final long source = directAddress(buffer, 1);
        if (source != 0) {
            UNSAFE.copyMemory(source, address, length);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < length; i++) {
                UNSAFE.putByte(address + i, buffer.get(i));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the elements into a buffer from its position, which then follows them, as {@code buffer.put(byte[])} would.
     * A direct buffer takes them in one copy.
     */
    void putInto(ByteBuffer buffer) {
        final int start = buffer.position();
        Objects.checkFromIndexSize(start, length, buffer.limit());
        final long target = directAddress(buffer, 1, (long) buffer.limit());
        if (target != 0) {
            UNSAFE.copyMemory(address, target + start, length);
        } else {
            for (int i = 0; i < length; i++) {
                buffer.put(start + i, UNSAFE.getByte(address + i));
            }
        }
        buffer.position(start + length);
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    /**
     * Copy the elements from a buffer from its position, which then follows them, as {@code buffer.get(byte[])} would.
     * A direct buffer gives them in one copy.
     */
    void getFrom(ByteBuffer buffer) {
        final int start = buffer.position();
        Objects.checkFromIndexSize(start, length, buffer.limit());
        final long source = directAddress(buffer, 1, (long) buffer.limit());
        if (source != 0) {
            UNSAFE.copyMemory(source + start, address, length);
        } else {
            for (int i = 0; i < length; i++) {
                UNSAFE.putByte(address + i, buffer.get(start + i));
            }
        }
        buffer.position(start + length);
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    /**
     * Copy the cells of a rectangle, row by row, into a buffer from its position, which then follows the copied
     * cells. A direct buffer takes each row in one copy. Not for packed grids.
     */
    void copyRegionTo(ByteBuffer buffer, int x, int y, int width, int height) {
        checkRegion(x, y, width, height);
        final int start = buffer.position();
        Objects.checkFromIndexSize(start, width * height, buffer.limit());
        final long target = directAddress(buffer, 1, (long) buffer.limit());
        for (int dy = 0; dy < height; dy++) {
            final int first = x + ((y + dy) << 7), offset = start + dy * width;
            if (target != 0) {
                UNSAFE.copyMemory(address + first, target + offset, width);
            } else {
                for (int dx = 0; dx < width; dx++) {
                    buffer.put(offset + dx, UNSAFE.getByte(address + (first + dx)));
                }
            }
        }
        buffer.position(start + width * height);
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    /**
     * Copy the cells of a rectangle, row by row, from a buffer from its position, which then follows the copied
     * cells. A direct buffer gives each row in one copy. Not for packed grids.
     */
    void copyRegionFrom(ByteBuffer buffer, int x, int y, int width, int height) {
        checkRegion(x, y, width, height);
        final int start = buffer.position();
        Objects.checkFromIndexSize(start, width * height, buffer.limit());
        final long source = directAddress(buffer, 1, (long) buffer.limit());
        for (int dy = 0; dy < height; dy++) {
            final int first = x + ((y + dy) << 7), offset = start + dy * width;
            if (source != 0) {
                UNSAFE.copyMemory(source + offset, address + first, width);
            } else {
                for (int dx = 0; dx < width; dx++) {
                    UNSAFE.putByte(address + (first + dx), buffer.get(offset + dx));
                }
            }
        }
        buffer.position(start + width * height);
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    private void checkRegion(int x, int y, int width, int height) {
        if (length != CELLS) {
            throw new UnsupportedOperationException("The cells of a packed grid are not bytes");
        } else if ((x < 0) || (y < 0) || (width < 0) || (height < 0) || (x + width > 128) || (y + height > 128)) {
            throw new IndexOutOfBoundsException("Region " + x + "," + y + " " + width + "x" + height + " is not within a grid");
        }
    }

    private static int checkLength(int length) {
        if ((length != CELLS) && (length != PACKED)) {
            throw new IllegalArgumentException("A grid has " + CELLS + " or " + PACKED + " elements, not " + length);
        }
        return length;
    }

    private final int length, mask;

    /** The length of a packed grid, which holds two nibbles per byte. */
    static final int PACKED = CELLS / 2;
    private static final long BYTE_ARRAY_BASE = UNSAFE.arrayBaseOffset(byte[].class);

    static {
        if (UNSAFE.arrayIndexScale(byte[].class) != 1) {
            throw new ExceptionInInitializerError("Unexpected byte[] layout");
        }
    }
}
