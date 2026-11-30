package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.util.ObjectUtils;

import java.nio.ByteBuffer;
import java.util.Random;

import static org.junit.Assert.*;

/**
 * Checks the byte grids that hold the terrain and the byte and nibble layers of a tile: packed grids of nibbles, the
 * copies into and out of the frames of the native editors, and the copies the undo manager makes.
 */
public class ByteGridTest {
    @Test
    public void packedGridsHoldTwoNibblesPerByte() {
        final ByteGrid grid = ByteGrid.filled(ByteGrid.PACKED, (byte) 0x53);
        assertEquals(ByteGrid.PACKED, grid.length());
        assertEquals(3, grid.nibble(0));
        assertEquals(5, grid.nibble(1));
        grid.setNibble(1, 12);
        grid.setNibble(16382, 9);
        assertEquals(3, grid.nibble(0));
        assertEquals(12, grid.nibble(1));
        assertEquals((byte) 0xc3, grid.get(0));
        assertEquals(9, grid.nibble(16382));
        assertEquals(5, grid.nibble(16383));
        // Only the four low bits of a value are stored
        grid.setNibble(2, 0x1f);
        assertEquals(15, grid.nibble(2));
        assertEquals(5, grid.nibble(3));

        final byte[] array = grid.toArray();
        assertEquals(ByteGrid.PACKED, array.length);
        assertTrue(ByteGrid.of(array).contentEquals(grid));
        assertFalse(ByteGrid.zeroed().contentEquals(ByteGrid.zeroed(ByteGrid.PACKED)));
        assertTrue(ByteGrid.filled(ByteGrid.PACKED, (byte) 0x77).isUniform((byte) 0x77));
    }

    @Test
    public void elementsMoveThroughBufferFrames() {
        final Random random = new Random(5);
        for (int length: new int[] {ByteGrid.CELLS, ByteGrid.PACKED}) {
            final byte[] values = new byte[length];
            random.nextBytes(values);
            final ByteGrid grid = ByteGrid.of(values);
            for (ByteBuffer buffer: new ByteBuffer[] {ByteBuffer.allocateDirect(length + 100), ByteBuffer.allocate(length + 100)}) {
                buffer.position(40);
                grid.putInto(buffer);
                assertEquals(40 + length, buffer.position());
                for (int i = 0; i < length; i += 37) {
                    assertEquals(values[i], buffer.get(40 + i));
                }
                final ByteGrid back = ByteGrid.zeroed(length);
                buffer.position(40);
                back.getFrom(buffer);
                assertEquals(40 + length, buffer.position());
                assertTrue(back.contentEquals(grid));
            }
        }
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void framesTooSmallAreRejected() {
        ByteGrid.zeroed().putInto(ByteBuffer.allocateDirect(ByteGrid.CELLS + 10).position(11));
    }

    @Test(expected = IllegalArgumentException.class)
    public void gridsHaveOneOrTwoCellsPerElement() {
        ByteGrid.of(new byte[100]);
    }

    @Test(expected = UnsupportedOperationException.class)
    public void packedGridsHaveNoRectanglesOfCells() {
        ByteGrid.zeroed(ByteGrid.PACKED).copyRegionTo(ByteBuffer.allocate(16), 0, 0, 2, 2);
    }

    @Test
    public void theUndoManagerCopiesGrids() {
        // Without compact history the undo manager copies whole buffers, grids among them
        final ByteGrid grid = ByteGrid.filled(ByteGrid.PACKED, (byte) 1);
        final ByteGrid copy = ObjectUtils.copyObject(grid);
        assertNotSame(grid, copy);
        assertTrue(copy.contentEquals(grid));
        copy.set(0, (byte) 2);
        assertEquals(1, grid.get(0));
        final IntGrid ints = IntGrid.filled(3);
        assertTrue(ObjectUtils.copyObject(ints).contentEquals(ints));
        final ShortGrid shorts = ShortGrid.filled((short) 4);
        assertTrue(ObjectUtils.copyObject(shorts).contentEquals(shorts));
    }
}
