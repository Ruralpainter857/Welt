package org.pepsoft.worldpainter;

import sun.misc.Unsafe;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Objects;

/**
 * The 128 by 128 four byte cells of one tile plane, in native memory instead of on the Java heap.
 *
 * <p>The cells are read and written through {@link Unsafe}, which the JIT compiles to the same plain memory accesses
 * as array elements, so that code walking a plane cell by cell runs as fast as on an {@code int[]}, while the plane
 * takes no heap and native code can work on it in place at {@link #address()}. Every index is reduced to the plane, so
 * that no access can reach memory outside it. The memory is freed once the grid is unreachable; every access keeps
 * the grid reachable until it is done.
 *
 * <p>Like an array, a grid is not thread safe; its owner guards it.
 */
final class IntGrid {
    private IntGrid(long address) {
        this.address = address;
        cleanable = CLEANER.register(this, new Release(address));
    }

    /** A new grid with all cells zero. */
    static IntGrid zeroed() {
        final IntGrid grid = new IntGrid(UNSAFE.allocateMemory(BYTES));
        UNSAFE.setMemory(grid.address, BYTES, (byte) 0);
        return grid;
    }

    /** A new grid holding a copy of {@code cells}, which must have {@link #CELLS} elements. */
    static IntGrid of(int[] cells) {
        if (cells.length != CELLS) {
            throw new IllegalArgumentException("A grid has " + CELLS + " cells, not " + cells.length);
        }
        final IntGrid grid = new IntGrid(UNSAFE.allocateMemory(BYTES));
        UNSAFE.copyMemory(cells, INT_ARRAY_BASE, null, grid.address, BYTES);
        return grid;
    }

    /** A new grid with every cell set to {@code value}. */
    static IntGrid filled(int value) {
        final IntGrid grid = new IntGrid(UNSAFE.allocateMemory(BYTES));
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
        for (int i = 0; i < CELLS; i++) {
            if (UNSAFE.getInt(address + ((long) i << 2)) != value) {
                Reference.reachabilityFence(this);
                return false;
            }
        }
        Reference.reachabilityFence(this);
        return true;
    }

    /** A new grid with the same cells. */
    IntGrid duplicate() {
        final IntGrid copy = new IntGrid(UNSAFE.allocateMemory(BYTES));
        UNSAFE.copyMemory(address, copy.address, BYTES);
        Reference.reachabilityFence(this);
        return copy;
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
        if (buffer.isDirect() && (buffer.order() == ByteOrder.nativeOrder())) {
            UNSAFE.copyMemory(address, UNSAFE.getLong(buffer, BUFFER_ADDRESS), BYTES);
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
        if (buffer.isDirect() && (buffer.order() == ByteOrder.nativeOrder())) {
            UNSAFE.copyMemory(UNSAFE.getLong(buffer, BUFFER_ADDRESS), address, BYTES);
            Reference.reachabilityFence(buffer);
        } else {
            for (int i = 0; i < CELLS; i++) {
                UNSAFE.putInt(address + ((long) i << 2), buffer.get(i));
            }
        }
        Reference.reachabilityFence(this);
    }

    /** Whether the cells of both grids are equal. */
    boolean contentEquals(IntGrid other) {
        if (other == this) {
            return true;
        }
        for (int i = 0; i < CELLS; i++) {
            if (UNSAFE.getInt(address + ((long) i << 2)) != UNSAFE.getInt(other.address + ((long) i << 2))) {
                Reference.reachabilityFence(this);
                Reference.reachabilityFence(other);
                return false;
            }
        }
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(other);
        return true;
    }

    /**
     * The address of the first cell, for native code working on the grid in place. It stays valid for as long as the
     * grid is reachable, which the caller must ensure for the duration of the native call.
     */
    long address() {
        return address;
    }

    /** Make sure the grid stays reachable, and its memory allocated, up to this point. */
    void keepAlive() {
        Reference.reachabilityFence(this);
    }

    private final long address;
    @SuppressWarnings({"unused", "FieldCanBeLocal"}) // Frees the memory when the grid becomes unreachable
    private final Cleaner.Cleanable cleanable;

    /** The cells per grid. */
    static final int CELLS = 128 * 128;
    private static final int MASK = CELLS - 1;
    private static final long BYTES = CELLS * 4L;
    private static final Unsafe UNSAFE;
    private static final long INT_ARRAY_BASE, BUFFER_ADDRESS;
    private static final Cleaner CLEANER = Cleaner.create();

    static {
        try {
            final Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            UNSAFE = (Unsafe) field.get(null);
            INT_ARRAY_BASE = UNSAFE.arrayBaseOffset(int[].class);
            if (UNSAFE.arrayIndexScale(int[].class) != 4) {
                throw new ExceptionInInitializerError("Unexpected int[] layout");
            }
            BUFFER_ADDRESS = UNSAFE.objectFieldOffset(Buffer.class.getDeclaredField("address"));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The cleaning action; it must not refer to the grid itself. */
    private record Release(long address) implements Runnable {
        @Override
        public void run() {
            UNSAFE.freeMemory(address);
        }
    }
}
