/*
 * WorldPainter - a map painting application for Minecraft.
 * Copyright (C) 2025 the Welt project and the WorldPainter contributors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package org.pepsoft.worldpainter.nativeapi;

/**
 * Compact native storage for complete 128 by 128 tile planes.
 *
 * <p>A plane is encoded losslessly by the native library and kept there behind an opaque handle, so that the Java
 * array can be discarded while a tile is idle. Every handle must be released exactly once. All methods report failure
 * (a zero handle or {@code false}) instead of throwing when the native library or one of its entry points is missing,
 * in which case callers keep the plane in Java.
 */
public final class NativeTileStore {
    private NativeTileStore() {
        // Utility class
    }

    /** The number of cells in a tile plane. */
    public static final int CELLS = 128 * 128;

    /**
     * Whether native plane storage can be used. It can be disabled with the system property
     * {@code welt.tileStorage.native=false}.
     */
    public static boolean isAvailable() {
        return ! unavailable && ENABLED && NativeLoader.areSlicesAvailable();
    }

    public static long store(byte[] cells) {
        if (! isAvailable() || (cells == null) || (cells.length != CELLS)) {
            return 0;
        }
        try {
            return nativeStoreBytes(cells);
        } catch (UnsatisfiedLinkError e) {
            unavailable = true;
            return 0;
        }
    }

    public static long store(short[] cells) {
        if (! isAvailable() || (cells == null) || (cells.length != CELLS)) {
            return 0;
        }
        try {
            return nativeStoreShorts(cells);
        } catch (UnsatisfiedLinkError e) {
            unavailable = true;
            return 0;
        }
    }

    public static long store(int[] cells) {
        if (! isAvailable() || (cells == null) || (cells.length != CELLS)) {
            return 0;
        }
        try {
            return nativeStoreInts(cells);
        } catch (UnsatisfiedLinkError e) {
            unavailable = true;
            return 0;
        }
    }

    /** Decode a stored plane into {@code cells}, which is left unchanged on failure. */
    public static boolean load(long handle, byte[] cells) {
        return (handle != 0) && (cells != null) && (cells.length == CELLS) && (nativeLoadBytes(handle, cells) == 0);
    }

    public static boolean load(long handle, short[] cells) {
        return (handle != 0) && (cells != null) && (cells.length == CELLS) && (nativeLoadShorts(handle, cells) == 0);
    }

    public static boolean load(long handle, int[] cells) {
        return (handle != 0) && (cells != null) && (cells.length == CELLS) && (nativeLoadInts(handle, cells) == 0);
    }

    /**
     * Read the cells along one edge of a stored plane of two or four byte cells, without decoding the plane: edge 0 is
     * the first row, 1 the last row, 2 the first column and 3 the last column, each from its first cell.
     *
     * @param cells Receives the 128 cells, as {@link #load(long, short[])} or {@link #load(long, int[])} would give
     *     them (two byte cells unsigned).
     * @return {@code true} if the cells were read, {@code false} if the plane keeps no edges or they could not be read,
     *     in which case {@code cells} may have been changed.
     */
    public static boolean loadEdge(long handle, int edge, int[] cells) {
        if ((handle == 0) || (cells == null) || (cells.length != 128) || (edge < 0) || (edge > 3) || edgesUnavailable) {
            return false;
        }
        try {
            return nativeLoadEdge(handle, edge, cells) == 0;
        } catch (UnsatisfiedLinkError e) {
            edgesUnavailable = true;
            return false;
        }
    }

    /** Free a stored plane. The handle must not be used afterwards. */
    public static void release(long handle) {
        if (handle != 0) {
            nativeRelease(handle);
        }
    }

    /** The encoded size of a stored plane in bytes. */
    public static int encodedSize(long handle) {
        return (handle != 0) ? nativeEncodedSize(handle) : -1;
    }

    /** The total encoded size of all stored planes in bytes, or zero when the store is unavailable. */
    public static long storedBytes() {
        if (! isAvailable()) {
            return 0;
        }
        try {
            return nativeStoredBytes();
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    private static native long nativeStoreBytes(byte[] cells);
    private static native long nativeStoreShorts(short[] cells);
    private static native long nativeStoreInts(int[] cells);
    private static native int nativeLoadBytes(long handle, byte[] cells);
    private static native int nativeLoadShorts(long handle, short[] cells);
    private static native int nativeLoadInts(long handle, int[] cells);
    private static native int nativeLoadEdge(long handle, int edge, int[] cells);
    private static native void nativeRelease(long handle);
    private static native int nativeEncodedSize(long handle);
    private static native long nativeStoredBytes();

    private static final boolean ENABLED = ! "false".equalsIgnoreCase(System.getProperty("welt.tileStorage.native"));
    /** Set when the loaded library predates {@link #loadEdge(long, int, int[])}. */
    private static volatile boolean edgesUnavailable;

    private static volatile boolean unavailable;
}
