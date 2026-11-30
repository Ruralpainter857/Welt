package org.pepsoft.worldpainter;

import java.lang.ref.Reference;
import java.nio.ShortBuffer;
import java.util.Objects;

/**
 * A {@link NativeGrid} of two byte cells, such as the water levels of a tall tile. Like a {@code short[]}, it holds
 * signed values; callers that store unsigned ones mask them as they would with the array.
 */
final class ShortGrid extends NativeGrid implements org.pepsoft.util.undo.Cloneable<ShortGrid> {
    private ShortGrid(boolean zero) {
        super(BYTES, zero);
    }

    private ShortGrid(ShortGrid source) {
        super(source);
    }

    /** A new grid with all cells zero. */
    static ShortGrid zeroed() {
        return new ShortGrid(true);
    }

    /** A new grid holding a copy of {@code cells}, which must have {@link #CELLS} elements. */
    static ShortGrid of(short[] cells) {
        if (cells.length != CELLS) {
            throw new IllegalArgumentException("A grid has " + CELLS + " cells, not " + cells.length);
        }
        final ShortGrid grid = new ShortGrid(false);
        grid.copyFrom(cells);
        return grid;
    }

    /** A new grid with every cell set to {@code value}. */
    static ShortGrid filled(short value) {
        final ShortGrid grid = new ShortGrid(false);
        grid.fill(value);
        return grid;
    }

    short get(int index) {
        try {
            return UNSAFE.getShort(address + ((long) (index & MASK) << 1));
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void set(int index, short value) {
        try {
            UNSAFE.putShort(address + ((long) (index & MASK) << 1), value);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void fill(short value) {
        for (int i = 0; i < CELLS; i++) {
            UNSAFE.putShort(address + ((long) i << 1), value);
        }
        Reference.reachabilityFence(this);
    }

    /** Whether every cell holds {@code value}. */
    boolean isUniform(short value) {
        boolean uniform = true;
        for (int i = 0; uniform && (i < CELLS); i++) {
            uniform = UNSAFE.getShort(address + ((long) i << 1)) == value;
        }
        Reference.reachabilityFence(this);
        return uniform;
    }

    /** A new grid with the same cells. */
    ShortGrid duplicate() {
        return new ShortGrid(this);
    }

    /** A copy, for the undo manager when it keeps whole buffers (see {@link TileHistoryStorage#ENABLED}). */
    @Override
    public ShortGrid clone() {
        return duplicate();
    }

    /** Whether the cells of both grids are equal. */
    boolean contentEquals(ShortGrid other) {
        return sameBytes(other);
    }

    /** The cells as a new array. */
    short[] toArray() {
        final short[] cells = new short[CELLS];
        copyTo(cells);
        return cells;
    }

    /** Copy the cells into {@code cells}, which must have {@link #CELLS} elements. */
    void copyTo(short[] cells) {
        Objects.checkFromIndexSize(0, CELLS, cells.length);
        UNSAFE.copyMemory(null, address, cells, SHORT_ARRAY_BASE, BYTES);
        Reference.reachabilityFence(this);
    }

    /** Copy {@code cells}, which must have {@link #CELLS} elements, into this grid. */
    void copyFrom(short[] cells) {
        Objects.checkFromIndexSize(0, CELLS, cells.length);
        UNSAFE.copyMemory(cells, SHORT_ARRAY_BASE, null, address, BYTES);
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells into a buffer, from its index 0 and regardless of its position and limit; the buffer must have
     * room for all of them. A direct buffer in native byte order takes them in one copy.
     */
    void copyTo(ShortBuffer buffer) {
        Objects.checkFromIndexSize(0, CELLS, buffer.capacity());
        final long target = directAddress(buffer, 2);
        if (target != 0) {
            UNSAFE.copyMemory(address, target, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                buffer.put(i, UNSAFE.getShort(address + ((long) i << 1)));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells from a buffer, from its index 0 and regardless of its position and limit; the buffer must hold
     * all of them. A direct buffer in native byte order gives them in one copy.
     */
    void copyFrom(ShortBuffer buffer) {
        Objects.checkFromIndexSize(0, CELLS, buffer.capacity());
        final long source = directAddress(buffer, 2);
        if (source != 0) {
            UNSAFE.copyMemory(source, address, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                UNSAFE.putShort(address + ((long) i << 1), buffer.get(i));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells of a rectangle, row by row, into a buffer from its position, which then follows the copied
     * cells. A direct buffer in native byte order takes each row in one copy.
     */
    void copyRegionTo(ShortBuffer buffer, int x, int y, int width, int height) {
        checkRegion(x, y, width, height);
        final int start = buffer.position();
        Objects.checkFromIndexSize(start, width * height, buffer.limit());
        final long target = directAddress(buffer, 2, (long) buffer.limit() << 1);
        for (int dy = 0; dy < height; dy++) {
            final int first = x + ((y + dy) << 7), offset = start + dy * width;
            if (target != 0) {
                UNSAFE.copyMemory(address + ((long) first << 1), target + ((long) offset << 1), (long) width << 1);
            } else {
                for (int dx = 0; dx < width; dx++) {
                    buffer.put(offset + dx, UNSAFE.getShort(address + ((long) (first + dx) << 1)));
                }
            }
        }
        buffer.position(start + width * height);
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(buffer);
    }

    /**
     * Copy the cells of a rectangle, row by row, from a buffer from its position, which then follows the copied
     * cells. A direct buffer in native byte order gives each row in one copy.
     */
    void copyRegionFrom(ShortBuffer buffer, int x, int y, int width, int height) {
        checkRegion(x, y, width, height);
        final int start = buffer.position();
        Objects.checkFromIndexSize(start, width * height, buffer.limit());
        final long source = directAddress(buffer, 2, (long) buffer.limit() << 1);
        for (int dy = 0; dy < height; dy++) {
            final int first = x + ((y + dy) << 7), offset = start + dy * width;
            if (source != 0) {
                UNSAFE.copyMemory(source + ((long) offset << 1), address + ((long) first << 1), (long) width << 1);
            } else {
                for (int dx = 0; dx < width; dx++) {
                    UNSAFE.putShort(address + ((long) (first + dx) << 1), buffer.get(offset + dx));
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

    private static final long BYTES = CELLS * 2L;
    private static final long SHORT_ARRAY_BASE = UNSAFE.arrayBaseOffset(short[].class);

    static {
        if (UNSAFE.arrayIndexScale(short[].class) != 2) {
            throw new ExceptionInInitializerError("Unexpected short[] layout");
        }
    }
}
