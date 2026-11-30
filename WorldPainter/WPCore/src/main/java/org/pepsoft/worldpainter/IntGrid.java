package org.pepsoft.worldpainter;

import java.lang.ref.Reference;
import java.nio.IntBuffer;
import java.util.Objects;

/** A {@link NativeGrid} of four byte cells, such as the heights of a tall tile. */
final class IntGrid extends NativeGrid implements org.pepsoft.util.undo.Cloneable<IntGrid> {
    private IntGrid(boolean zero) {
        super(BYTES, zero);
    }

    private IntGrid(IntGrid source) {
        super(source);
    }

    /** A new grid with all cells zero. */
    static IntGrid zeroed() {
        return new IntGrid(true);
    }

    /** A new grid holding a copy of {@code cells}, which must have {@link #CELLS} elements. */
    static IntGrid of(int[] cells) {
        if (cells.length != CELLS) {
            throw new IllegalArgumentException("A grid has " + CELLS + " cells, not " + cells.length);
        }
        final IntGrid grid = new IntGrid(false);
        grid.copyFrom(cells);
        return grid;
    }

    /** A new grid with every cell set to {@code value}. */
    static IntGrid filled(int value) {
        final IntGrid grid = new IntGrid(false);
        grid.fill(value);
        return grid;
    }

    int get(int index) {
        try {
            return UNSAFE.getInt(address + ((long) (index & MASK) << 2));
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void set(int index, int value) {
        try {
            UNSAFE.putInt(address + ((long) (index & MASK) << 2), value);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    void fill(int value) {
        for (int i = 0; i < CELLS; i++) {
            UNSAFE.putInt(address + ((long) i << 2), value);
        }
        Reference.reachabilityFence(this);
    }

    /** Whether every cell holds {@code value}. */
    boolean isUniform(int value) {
        boolean uniform = true;
        for (int i = 0; uniform && (i < CELLS); i++) {
            uniform = UNSAFE.getInt(address + ((long) i << 2)) == value;
        }
        Reference.reachabilityFence(this);
        return uniform;
    }

    /** A new grid with the same cells. */
    IntGrid duplicate() {
        return new IntGrid(this);
    }

    /** A copy, for the undo manager when it keeps whole buffers (see {@link TileHistoryStorage#ENABLED}). */
    @Override
    public IntGrid clone() {
        return duplicate();
    }

    /** Whether the cells of both grids are equal. */
    boolean contentEquals(IntGrid other) {
        return sameBytes(other);
    }

    /** The cells as a new array. */
    int[] toArray() {
        final int[] cells = new int[CELLS];
        copyTo(cells);
        return cells;
    }

    /** Copy the cells into {@code cells}, which must have {@link #CELLS} elements. */
    void copyTo(int[] cells) {
        Objects.checkFromIndexSize(0, CELLS, cells.length);
        UNSAFE.copyMemory(null, address, cells, INT_ARRAY_BASE, BYTES);
        Reference.reachabilityFence(this);
    }

    /** Copy {@code cells}, which must have {@link #CELLS} elements, into this grid. */
    void copyFrom(int[] cells) {
        Objects.checkFromIndexSize(0, CELLS, cells.length);
        UNSAFE.copyMemory(cells, INT_ARRAY_BASE, null, address, BYTES);
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells into a buffer, from its index 0 and regardless of its position and limit; the buffer must have
     * room for all of them. A direct buffer in native byte order takes them in one copy.
     */
    void copyTo(IntBuffer buffer) {
        Objects.checkFromIndexSize(0, CELLS, buffer.capacity());
        final long target = directAddress(buffer, 4);
        if (target != 0) {
            UNSAFE.copyMemory(address, target, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                buffer.put(i, UNSAFE.getInt(address + ((long) i << 2)));
            }
        }
        Reference.reachabilityFence(this);
    }

    /**
     * Copy the cells from a buffer, from its index 0 and regardless of its position and limit; the buffer must hold
     * all of them. A direct buffer in native byte order gives them in one copy.
     */
    void copyFrom(IntBuffer buffer) {
        Objects.checkFromIndexSize(0, CELLS, buffer.capacity());
        final long source = directAddress(buffer, 4);
        if (source != 0) {
            UNSAFE.copyMemory(source, address, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                UNSAFE.putInt(address + ((long) i << 2), buffer.get(i));
            }
        }
        Reference.reachabilityFence(this);
    }

    private static final long BYTES = CELLS * 4L;
    private static final long INT_ARRAY_BASE = UNSAFE.arrayBaseOffset(int[].class);

    static {
        if (UNSAFE.arrayIndexScale(int[].class) != 4) {
            throw new ExceptionInInitializerError("Unexpected int[] layout");
        }
    }
}
