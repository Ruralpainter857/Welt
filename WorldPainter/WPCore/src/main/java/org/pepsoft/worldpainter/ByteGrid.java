package org.pepsoft.worldpainter;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * A {@link NativeGrid} of one byte cells, such as the terrain of a tile. Like a {@code byte[]}, it holds signed values;
 * callers that store unsigned ones mask them as they would with the array.
 */
final class ByteGrid extends NativeGrid {
    private ByteGrid(boolean zero) {
        super(BYTES, zero);
    }

    private ByteGrid(ByteGrid source) {
        super(source);
    }

    /** A new grid with all cells zero. */
    static ByteGrid zeroed() {
        return new ByteGrid(true);
    }

    /** A new grid holding a copy of {@code cells}, which must have {@link #CELLS} elements. */
    static ByteGrid of(byte[] cells) {
        if (cells.length != CELLS) {
            throw new IllegalArgumentException("A grid has " + CELLS + " cells, not " + cells.length);
        }
        final ByteGrid grid = new ByteGrid(false);
        grid.copyFrom(cells);
        return grid;
    }

    /** A new grid with every cell set to {@code value}. */
    static ByteGrid filled(byte value) {
        final ByteGrid grid = new ByteGrid(false);
        grid.fill(value);
        return grid;
    }

    byte get(int index) {
        try {
            return UNSAFE.getByte(address + (index & MASK));
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void set(int index, byte value) {
        try {
            UNSAFE.putByte(address + (index & MASK), value);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void fill(byte value) {
        for (int i = 0; i < CELLS; i++) {
            UNSAFE.putByte(address + i, value);
        }
        Reference.reachabilityFence(this);
    }

    /** Whether every cell holds {@code value}. */
    boolean isUniform(byte value) {
        boolean uniform = true;
        for (int i = 0; uniform && (i < CELLS); i++) {
            uniform = UNSAFE.getByte(address + i) == value;
        }
        Reference.reachabilityFence(this);
        return uniform;
    }

    /** A new grid with the same cells. */
    ByteGrid duplicate() {
        return new ByteGrid(this);
    }

    /** Whether the cells of both grids are equal. */
    boolean contentEquals(ByteGrid other) {
        return sameBytes(other);
    }

    /** The cells as a new array. */
    byte[] toArray() {
        final byte[] cells = new byte[CELLS];
        copyTo(cells);
        return cells;
    }

    /** Copy the cells into {@code cells}, which must have {@link #CELLS} elements. */
    void copyTo(byte[] cells) {
        Objects.checkFromIndexSize(0, CELLS, cells.length);
        UNSAFE.copyMemory(null, address, cells, BYTE_ARRAY_BASE, BYTES);
        Reference.reachabilityFence(this);
    }

    /** Copy {@code cells}, which must have {@link #CELLS} elements, into this grid. */
    void copyFrom(byte[] cells) {
        Objects.checkFromIndexSize(0, CELLS, cells.length);
        UNSAFE.copyMemory(cells, BYTE_ARRAY_BASE, null, address, BYTES);
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells into a buffer, from its index 0 and regardless of its position and limit; the buffer must have
     * room for all of them. A direct buffer takes them in one copy.
     */
    void copyTo(ByteBuffer buffer) {
        Objects.checkFromIndexSize(0, CELLS, buffer.capacity());
        final long target = directAddress(buffer, 1);
        if (target != 0) {
            UNSAFE.copyMemory(address, target, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                buffer.put(i, UNSAFE.getByte(address + i));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells from a buffer, from its index 0 and regardless of its position and limit; the buffer must hold
     * all of them. A direct buffer gives them in one copy.
     */
    void copyFrom(ByteBuffer buffer) {
        Objects.checkFromIndexSize(0, CELLS, buffer.capacity());
        final long source = directAddress(buffer, 1);
        if (source != 0) {
            UNSAFE.copyMemory(source, address, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                UNSAFE.putByte(address + i, buffer.get(i));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells of a rectangle, row by row, into a buffer from its position, which then follows the copied
     * cells. A direct buffer takes each row in one copy.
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
     * cells. A direct buffer gives each row in one copy.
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

    private static void checkRegion(int x, int y, int width, int height) {
        if ((x < 0) || (y < 0) || (width < 0) || (height < 0) || (x + width > 128) || (y + height > 128)) {
            throw new IndexOutOfBoundsException("Region " + x + "," + y + " " + width + "x" + height + " is not within a grid");
        }
    }

    private static final long BYTES = CELLS;
    private static final long BYTE_ARRAY_BASE = UNSAFE.arrayBaseOffset(byte[].class);

    static {
        if (UNSAFE.arrayIndexScale(byte[].class) != 1) {
            throw new ExceptionInInitializerError("Unexpected byte[] layout");
        }
    }
}
