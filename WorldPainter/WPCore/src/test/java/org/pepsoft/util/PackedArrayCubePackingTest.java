package org.pepsoft.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.pepsoft.worldpainter.nativeapi.Native;

import java.util.*;

import static org.junit.Assert.assertArrayEquals;

/**
 * Checks the Java palette packing against a straightforward reference that looks every value up in the palette, for
 * every index width and layout, with runs, {@code null} values and values that are equal without being the same
 * instance.
 */
public final class PackedArrayCubePackingTest {
    private static final String PALETTE_INDEX_STORAGE_KEY = "welt.packedArrayCube.compactPaletteStorage";

    private String previousExport;

    @Before
    public void useJavaPacking() {
        previousExport = System.getProperty(Native.EXPORT_KEY);
        System.setProperty(Native.EXPORT_KEY, "false");
    }

    @After
    public void restoreExportSwitch() {
        if (previousExport == null) {
            System.clearProperty(Native.EXPORT_KEY);
        } else {
            System.setProperty(Native.EXPORT_KEY, previousExport);
        }
    }

    @Test
    public void packingMatchesThePerValueReference() {
        checkPackingAgainstReference();
    }

    @Test
    public void packingFromPaletteIndexStorageMatchesThePerValueReference() {
        final String previous = System.getProperty(PALETTE_INDEX_STORAGE_KEY);
        System.setProperty(PALETTE_INDEX_STORAGE_KEY, "true");
        try {
            checkPackingAgainstReference();
        } finally {
            if (previous == null) {
                System.clearProperty(PALETTE_INDEX_STORAGE_KEY);
            } else {
                System.setProperty(PALETTE_INDEX_STORAGE_KEY, previous);
            }
        }
    }

    private static void checkPackingAgainstReference() {
        final Random random = new Random(20261123);
        for (int paletteSize: new int[] {1, 2, 3, 15, 16, 17, 31, 33, 100, 300, 4096}) {
            for (int minimumWordSize: new int[] {1, 4}) {
                for (boolean straddleLongs: new boolean[] {false, true}) {
                    for (int variant = 0; variant < 5; variant++) {
                        final String[] values = values(random, paletteSize, variant);
                        final String nullSubstitute = (variant == 2) ? "substitute" : null;
                        final PackedArrayCube<String> cube = new PackedArrayCube<>(16, minimumWordSize, straddleLongs, String.class);
                        for (int i = 0; i < values.length; i++) {
                            cube.setValue(i & 15, (i >> 4) & 15, i >> 8, values[i]);
                        }
                        final PackedArrayCube<String>.PackedData packed = cube.pack(nullSubstitute);
                        final Reference expected = reference(values, nullSubstitute, minimumWordSize, straddleLongs);
                        final String context = "palette " + paletteSize + ", word " + minimumWordSize + ", straddle "
                                + straddleLongs + ", variant " + variant;
                        assertArrayEquals(context, expected.palette, packed.palette);
                        assertArrayEquals(context, expected.data, packed.data);
                    }
                }
            }
        }
    }

    /**
     * Cube contents in storage order: variant 0 is random, 1 has long runs, 2 adds {@code null} values, 3 uses a fresh
     * but equal instance for every value and 4 alternates between two equal instances of each value.
     */
    private static String[] values(Random random, int paletteSize, int variant) {
        final String[] states = new String[paletteSize], twins = new String[paletteSize];
        for (int i = 0; i < paletteSize; i++) {
            states[i] = "state-" + i;
            twins[i] = new String(states[i]);
        }
        final String[] values = new String[4096];
        int run = 0;
        String current = states[0];
        for (int i = 0; i < values.length; i++) {
            if ((variant == 1) || (variant == 2)) {
                if (run-- <= 0) {
                    current = states[random.nextInt(paletteSize)];
                    run = random.nextInt(200);
                }
                values[i] = ((variant == 2) && (random.nextInt(9) == 0)) ? null : current;
            } else {
                values[i] = states[(paletteSize == 4096) ? i : random.nextInt(paletteSize)];
            }
            if ((variant == 3) && (values[i] != null)) {
                values[i] = new String(values[i]);
            } else if ((variant == 4) && ((i & 1) != 0)) {
                values[i] = twins[Integer.parseInt(values[i].substring(6))];
            }
        }
        return values;
    }

    private record Reference(String[] palette, long[] data) { }

    private static Reference reference(String[] values, String nullSubstitute, int minimumWordSize, boolean straddleLongs) {
        final Map<String, Integer> indices = new HashMap<>();
        final List<String> palette = new ArrayList<>();
        for (String value: values) {
            indices.computeIfAbsent((value == null) ? nullSubstitute : value, key -> {
                palette.add(key);
                return palette.size() - 1;
            });
        }
        final int bits = Math.max((int) Math.ceil(Math.log(palette.size()) / Math.log(2)), minimumWordSize);
        final long[] data;
        if (straddleLongs) {
            data = new long[64 * bits];
            for (int i = 0; i < values.length; i++) {
                final long index = indices.get((values[i] == null) ? nullSubstitute : values[i]);
                for (int bit = 0; bit < bits; bit++) {
                    if ((index & (1L << bit)) != 0) {
                        final int position = i * bits + bit;
                        data[position >> 6] |= 1L << (position & 63);
                    }
                }
            }
        } else {
            final int perLong = 64 / bits;
            data = new long[(values.length + perLong - 1) / perLong];
            for (int i = 0; i < values.length; i++) {
                final long index = indices.get((values[i] == null) ? nullSubstitute : values[i]);
                data[i / perLong] |= index << ((i % perLong) * bits);
            }
        }
        return new Reference(palette.toArray(new String[0]), data);
    }
}
