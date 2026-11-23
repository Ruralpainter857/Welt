package org.pepsoft.worldpainter.exporting;

import org.pepsoft.minecraft.Chunk;

import java.util.Arrays;

/**
 * The highest block of the sub surface layer of each column of the chunk the current thread is creating, as
 * {@link WorldPainterChunkFactory} determines it, for the layer exporters it runs on that chunk. Working this out takes
 * a noise sample and the heights of the four neighbouring columns, so the exporters that need it ask here first.
 */
public final class SubsurfaceDepths {
    private SubsurfaceDepths() {
        // Utility class
    }

    /**
     * The highest block of the sub surface layer of a column of {@code chunk}.
     *
     * @return The height, or {@link #UNKNOWN} if it is not known for that chunk and column.
     */
    public static int get(Chunk chunk, int xInChunk, int zInChunk) {
        final Columns columns = COLUMNS.get();
        return (columns.chunk == chunk) ? columns.heights[(xInChunk << 4) | zInChunk] : UNKNOWN;
    }

    /** Start recording the columns of a chunk. */
    static void begin(Chunk chunk) {
        final Columns columns = COLUMNS.get();
        columns.chunk = chunk;
        Arrays.fill(columns.heights, UNKNOWN);
    }

    static void set(int xInChunk, int zInChunk, int height) {
        COLUMNS.get().heights[(xInChunk << 4) | zInChunk] = height;
    }

    /** Stop recording, and forget the chunk. */
    static void end() {
        COLUMNS.get().chunk = null;
    }

    /** Returned by {@link #get(Chunk, int, int)} for a column that is not known. */
    public static final int UNKNOWN = Integer.MIN_VALUE;

    private static final class Columns {
        Chunk chunk;
        final int[] heights = new int[256];
    }

    private static final ThreadLocal<Columns> COLUMNS = ThreadLocal.withInitial(Columns::new);
}
