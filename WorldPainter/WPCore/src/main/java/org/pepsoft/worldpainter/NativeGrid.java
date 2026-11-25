package org.pepsoft.worldpainter;

import sun.misc.Unsafe;

import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.nio.Buffer;
import java.nio.ByteOrder;

/**
 * The 128 by 128 cells of one tile plane, in native memory instead of on the Java heap.
 *
 * <p>The cells are read and written through {@link Unsafe}, which the JIT compiles to the same plain memory accesses
 * as array elements, so that code walking a plane cell by cell runs as fast as on an array, while the plane takes no
 * heap and native code can work on it in place at {@link #address()}. Every index is reduced to the plane, so that no
 * access can reach memory outside it. The memory is freed once the grid is unreachable; every access keeps the grid
 * reachable until it is done.
 *
 * <p>Like an array, a grid is not thread safe; its owner guards it.
 */
abstract class NativeGrid {
    /** A grid of {@code bytes} bytes, all zero if {@code zero} is set and undefined otherwise. */
    NativeGrid(long bytes, boolean zero) {
        address = UNSAFE.allocateMemory(bytes);
        if (zero) {
            UNSAFE.setMemory(address, bytes, (byte) 0);
        }
        this.bytes = bytes;
        cleanable = CLEANER.register(this, new Release(address));
    }

    /** A grid holding a copy of the cells of {@code source}. */
    NativeGrid(NativeGrid source) {
        this(source.bytes, false);
        UNSAFE.copyMemory(source.address, address, bytes);
        Reference.reachabilityFence(source);
    }

    /**
     * The address of the first cell, for native code working on the grid in place. It stays valid for as long as the
     * grid is reachable, which the caller must ensure for the duration of the native call.
     */
    final long address() {
        return address;
    }

    /** Make sure the grid stays reachable, and its memory allocated, up to this point. */
    final void keepAlive() {
        Reference.reachabilityFence(this);
    }

    /** Whether both grids hold the same bytes. */
    final boolean sameBytes(NativeGrid other) {
        if (other == this) {
            return true;
        } else if (other.bytes != bytes) {
            return false;
        }
        boolean same = true;
        for (long offset = 0; same && (offset < bytes); offset += 8) {
            same = UNSAFE.getLong(address + offset) == UNSAFE.getLong(other.address + offset);
        }
        Reference.reachabilityFence(this);
        Reference.reachabilityFence(other);
        return same;
    }

    /** The address of a direct buffer in native byte order with room for this grid at its index 0, or 0 if it is not one. */
    final long directAddress(Buffer buffer, int elementSize) {
        return directAddress(buffer, elementSize, bytes);
    }

    /**
     * The address of index 0 of a direct buffer of at least {@code required} bytes, in native byte order unless its
     * elements are single bytes, or 0 if it is not one.
     */
    static long directAddress(Buffer buffer, int elementSize, long required) {
        // The order of a buffer of single bytes makes no difference
        if (buffer.isDirect() && (buffer.capacity() * (long) elementSize >= required)
                && ((elementSize == 1) || (order(buffer) == ByteOrder.nativeOrder()))) {
            return UNSAFE.getLong(buffer, BUFFER_ADDRESS);
        } else {
            return 0;
        }
    }

    private static ByteOrder order(Buffer buffer) {
        if (buffer instanceof java.nio.IntBuffer ints) {
            return ints.order();
        } else if (buffer instanceof java.nio.ShortBuffer shorts) {
            return shorts.order();
        } else if (buffer instanceof java.nio.ByteBuffer bytes) {
            return bytes.order();
        } else {
            return null;
        }
    }

    /** The address of the first cell. */
    final long address;
    private final long bytes;
    @SuppressWarnings({"unused", "FieldCanBeLocal"}) // Frees the memory when the grid becomes unreachable
    private final Cleaner.Cleanable cleanable;

    /** The cells per grid. */
    static final int CELLS = 128 * 128;
    static final int MASK = CELLS - 1;
    static final Unsafe UNSAFE;
    private static final long BUFFER_ADDRESS;
    private static final Cleaner CLEANER = Cleaner.create();

    static {
        try {
            final Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            UNSAFE = (Unsafe) field.get(null);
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
