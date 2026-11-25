package org.pepsoft.worldpainter;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Random;

import static org.junit.Assert.*;

/**
 * Checks that a native grid holds exactly what an {@code int[]} would, through every way of reading and writing it,
 * and that no index reaches outside it.
 */
public class IntGridTest {
    @Test
    public void cellsRoundTripThroughEveryAccessPath() {
        final Random random = new Random(3);
        final int[] cells = new int[IntGrid.CELLS];
        for (int i = 0; i < cells.length; i++) {
            cells[i] = random.nextInt();
        }
        final IntGrid grid = IntGrid.of(cells);
        assertArrayEquals(cells, grid.toArray());
        for (int i = 0; i < cells.length; i += 97) {
            assertEquals(cells[i], grid.get(i));
        }

        final IntGrid copy = grid.duplicate();
        assertTrue(copy.contentEquals(grid));
        copy.set(5000, cells[5000] + 1);
        assertFalse(copy.contentEquals(grid));
        assertEquals(cells[5000], grid.get(5000));

        // Direct buffers in native order take one copy, other buffers go cell by cell
        for (IntBuffer buffer: new IntBuffer[] {
                ByteBuffer.allocateDirect(IntGrid.CELLS * 4 + 64).order(ByteOrder.nativeOrder()).position(64).slice()
                        .order(ByteOrder.nativeOrder()).asIntBuffer(),
                IntBuffer.allocate(IntGrid.CELLS)}) {
            grid.copyTo(buffer);
            for (int i = 0; i < cells.length; i += 61) {
                assertEquals(cells[i], buffer.get(i));
            }
            final IntGrid back = IntGrid.zeroed();
            back.copyFrom(buffer);
            assertTrue(back.contentEquals(grid));
        }

        final int[] array = new int[IntGrid.CELLS];
        grid.copyTo(array);
        assertArrayEquals(cells, array);
        final IntGrid fromArray = IntGrid.zeroed();
        fromArray.copyFrom(array);
        assertTrue(fromArray.contentEquals(grid));
    }

    @Test
    public void uniformGridsAndIndicesOutsideThePlane() {
        final IntGrid grid = IntGrid.filled(-7);
        assertTrue(grid.isUniform(-7));
        assertFalse(grid.isUniform(0));
        assertTrue(IntGrid.zeroed().isUniform(0));
        grid.set(IntGrid.CELLS - 1, 42);
        assertFalse(grid.isUniform(-7));
        // Indices are reduced to the plane, so that no access can reach memory outside it
        assertEquals(42, grid.get(-1));
        grid.set(IntGrid.CELLS + 3, 11);
        assertEquals(11, grid.get(3));
        grid.fill(9);
        assertTrue(grid.isUniform(9));
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void arraysOfTheWrongSizeAreRejected() {
        IntGrid.zeroed().copyTo(new int[IntGrid.CELLS - 1]);
    }

    @Test(expected = IllegalArgumentException.class)
    public void gridsAreMadeFromCompletePlanesOnly() {
        IntGrid.of(new int[16]);
    }
}
