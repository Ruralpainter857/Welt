package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.util.ObjectUtils;

import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.Random;

import static org.junit.Assert.*;

/** Checks that a bit grid behaves as the {@link BitSet} it replaces in tiles, within its capacity. */
public class BitGridTest {
    @Test
    public void behavesAsABitSet() {
        final Random random = new Random(17);
        for (int capacity: new int[] {BitGrid.CELLS, BitGrid.CHUNKS}) {
            final BitGrid grid = BitGrid.zeroed(capacity);
            final BitSet reference = new BitSet(capacity);
            assertTrue(grid.isEmpty());
            assertEquals(-1, grid.nextSetBit(0));
            for (int step = 0; step < 2000; step++) {
                final int index = random.nextInt(capacity);
                switch (random.nextInt(4)) {
                    case 0 -> { grid.set(index); reference.set(index); }
                    case 1 -> { grid.clear(index); reference.clear(index); }
                    case 2 -> { final boolean value = random.nextBoolean(); grid.set(index, value); reference.set(index, value); }
                    default -> {
                        final int to = index + random.nextInt(capacity - index + 1);
                        grid.set(index, to);
                        reference.set(index, to);
                    }
                }
                final int probe = random.nextInt(capacity);
                assertEquals(reference.get(probe), grid.get(probe));
                assertEquals(reference.nextSetBit(probe), grid.nextSetBit(probe));
            }
            assertEquals(reference, grid.toBitSet());
            assertEquals(reference.length(), grid.length());
            assertEquals(reference.cardinality(), grid.cardinality());
            assertEquals(reference.isEmpty(), grid.isEmpty());
            assertFalse(grid.get(capacity + 5));
            assertEquals(-1, grid.nextSetBit(capacity + 5));
            assertTrue(BitGrid.of(reference, capacity).contentEquals(grid));

            // The bytes are those of BitSet.toByteArray(), padded to the capacity
            final ByteBuffer buffer = ByteBuffer.allocateDirect(capacity / 8 + 16);
            grid.copyTo(buffer, 16);
            final byte[] expected = reference.toByteArray();
            for (int i = 0; i < capacity / 8; i++) {
                assertEquals((i < expected.length) ? expected[i] : 0, buffer.get(16 + i));
            }
            final BitGrid back = BitGrid.zeroed(capacity);
            back.copyFrom(buffer, 16);
            assertTrue(back.contentEquals(grid));

            final BitGrid copy = ObjectUtils.copyObject(grid);
            assertNotSame(grid, copy);
            assertTrue(copy.contentEquals(grid));
            grid.clear();
            assertTrue(grid.isEmpty());
            assertFalse(copy.isEmpty() && ! reference.isEmpty());
        }
    }

    @Test
    public void bitsBeyondTheCapacityAreDropped() {
        // As a tile's bit set kept them, unseen: they lie outside the tile
        final BitGrid grid = BitGrid.zeroed(BitGrid.CHUNKS);
        grid.set(64);
        grid.set(60, 70);
        assertFalse(grid.get(64));
        assertEquals(64, grid.length());
        assertEquals(4, grid.cardinality());
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void negativeBitsAreRejected() {
        BitGrid.zeroed(BitGrid.CHUNKS).set(-1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void bitSetsMustFitTheGrid() {
        final BitSet bits = new BitSet();
        bits.set(64);
        BitGrid.of(bits, BitGrid.CHUNKS);
    }
}
