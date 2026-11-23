package org.pepsoft.util;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertSame;

/**
 * A cube keeps up to 256 distinct values as one byte each and switches to one reference per value beyond that. Either
 * way it must return exactly the instances stored, in every access path.
 */
public final class PackedArrayCubeCompactValuesTest {
    @Test
    public void readsReturnTheStoredInstancesThroughGrowthAndFills() {
        final Random random = new Random(7);
        for (int distinct: new int[] {1, 2, 17, 255, 256, 257, 600}) {
            final String[] states = states(distinct);
            final PackedArrayCube<String> cube = new PackedArrayCube<>(16, 4, false, String.class);
            final String[] model = new String[4096];
            for (int step = 0; step < 20000; step++) {
                if (step == 9000) {
                    final String value = states[random.nextInt(distinct)];
                    cube.fill(value);
                    java.util.Arrays.fill(model, value);
                }
                final int index = random.nextInt(4096);
                final String value = (random.nextInt(50) == 0) ? null : states[random.nextInt(distinct)];
                cube.setValue(index & 15, (index >> 4) & 15, index >> 8, value);
                model[index] = value;
            }
            assertSameValues(model, cube);
        }
    }

    @Test
    public void packedCubesUnpackToTheSameValues() {
        final Random random = new Random(11);
        for (int distinct: new int[] {1, 3, 16, 17, 200, 256, 257, 1000}) {
            for (boolean straddleLongs: new boolean[] {false, true}) {
                final String[] states = states(distinct);
                final PackedArrayCube<String> source = new PackedArrayCube<>(16, 4, straddleLongs, String.class);
                for (int i = 0; i < 4096; i++) {
                    source.setValue(i & 15, (i >> 4) & 15, i >> 8, states[(distinct <= 256) ? random.nextInt(distinct) : (i % distinct)]);
                }
                final PackedArrayCube<String>.PackedData packed = source.pack();
                final PackedArrayCube<String> unpacked = new PackedArrayCube<>(16, packed.data, packed.palette, 4, straddleLongs, String.class);
                final String[] expected = new String[4096];
                for (int i = 0; i < 4096; i++) {
                    expected[i] = source.getValueAtIndex(i);
                }
                assertSameValues(expected, unpacked);
                final PackedArrayCube<String>.PackedData repacked = unpacked.pack();
                assertArrayEquals(packed.palette, repacked.palette);
                assertArrayEquals(packed.data, repacked.data);
                // The unpacked cube keeps working after it has been decoded
                unpacked.setValue(1, 2, 3, "added");
                expected[1 | (2 << 4) | (3 << 8)] = "added";
                assertSameValues(expected, unpacked);
            }
        }
    }

    @Test
    public void smallCubesKeepWorking() {
        final PackedArrayCube<String> cube = new PackedArrayCube<>(4, 1, false, String.class);
        final String[] model = new String[64];
        for (int i = 0; i < 64; i++) {
            model[i] = "biome-" + (i % 5);
            cube.setValue(i & 3, (i >> 2) & 3, i >> 4, model[i]);
        }
        assertSameValues(model, cube);
    }

    private static String[] states(int count) {
        final String[] states = new String[count];
        for (int i = 0; i < count; i++) {
            states[i] = "state-" + i;
        }
        return states;
    }

    private static void assertSameValues(String[] expected, PackedArrayCube<String> cube) {
        final String[] copy = new String[expected.length + 3];
        cube.copyValuesTo(copy, 3);
        for (int i = 0; i < expected.length; i++) {
            final int x = (expected.length == 4096) ? (i & 15) : (i & 3);
            final int y = (expected.length == 4096) ? ((i >> 4) & 15) : ((i >> 2) & 3);
            final int z = (expected.length == 4096) ? (i >> 8) : (i >> 4);
            assertSame("value " + i, expected[i], cube.getValueAtIndex(i));
            assertSame("value " + i, expected[i], cube.getValue(x, y, z));
            assertSame("copy " + i, expected[i], copy[i + 3]);
        }
    }
}
