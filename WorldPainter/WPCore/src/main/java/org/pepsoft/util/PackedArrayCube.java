package org.pepsoft.util;

import org.pepsoft.worldpainter.nativeapi.Native;
import org.pepsoft.worldpainter.nativeapi.NativeLoader;
import org.pepsoft.worldpainter.nativeapi.NativeSlices;

import java.lang.reflect.Array;
import java.util.*;

/**
 * A configurable-sized cube of values packed into a {@code long} array of indexes and a linear palette.
 */
public class PackedArrayCube<T> {
    /**
     * Create an empty packed array cube of the specified size.
     *
     * @param size            Length of one edge of the cube.
     * @param minimumWordSize The minimum word size for the packed data. In Minecraft this varies, from 4 for block
     *                        states (resulting in unnecessarily large arrays) to 1 for biomes.
     * @param straddleLongs   Whether palette indexes are allowed to straddle two longs in the packed data array. It
     *                        seems that Minecraft 1.15 supports this, whereas Minecraft 1.16+ does not.
     * @param type            The type of values to be stored in the packed array cube.
     */
    @SuppressWarnings("unchecked") // Guaranteed by Java library
    public PackedArrayCube(int size, int minimumWordSize, boolean straddleLongs, Class<T> type) {
        this.minimumWordSize = minimumWordSize;
        this.straddleLongs = straddleLongs;
        this.type = type;
        bitsPerCoordinate = (int) Math.ceil(Math.log(size) / Math.log(2));
        arraySize = size * size * size;
        paletteIndexStorage = Boolean.getBoolean("welt.packedArrayCube.compactPaletteStorage");
        if (paletteIndexStorage) {
            buildEmptyPaletteIndexView();
        } else if ((arraySize > MAX_COMPACT_PALETTE)
                && (! "false".equalsIgnoreCase(System.getProperty("welt.packedArrayCube.compactValues")))) {
            compactIndexes = new byte[arraySize];
            compactPalette = (T[]) Array.newInstance(type, 1);
        } else {
            values = (T[]) Array.newInstance(type, arraySize);
        }
    }

    /**
     * Create a packed array cube of the specified size by unpacking an existing data array and palette.
     *
     * @param size            Length of one edge of the cube.
     * @param data            The data array to unpack.
     * @param palette         The palette of values.
     * @param minimumWordSize The minimum word size for the packed data. In Minecraft this varies, from 4 for block
     *                        states (resulting in unnecessarily large arrays) to 1 for biomes.
     * @param straddleLongs   Whether palette indexes are allowed to straddle two longs in the packed data array. It
     *                        seems that Minecraft 1.15 supports this, whereas Minecraft 1.16+ does not.
     * @param type            The type of values to be stored in the packed array cube.
     */
    public PackedArrayCube(int size, long[] data, T[] palette, int minimumWordSize, boolean straddleLongs, Class<T> type) {
        this(size, minimumWordSize, straddleLongs, type);

        // Sanity check
        for (int i = 0; i < palette.length; i++) {
            if ((palette[i] != null) && (! type.isAssignableFrom(palette[i].getClass()))) {
                throw new IllegalArgumentException("Palette[" + i + "] is not a " + type.getSimpleName() + " (actual type: " + palette[i].getClass().getName() + "; value: " + palette[i] + ")");
            }
        }

        final int wordSize = Math.max(minimumWordSize, (int) Math.ceil(Math.log(palette.length) / Math.log(2)));
        final int expectedPackedDataArrayLengthInBytes = wordSize * arraySize / 8;
        final int dataArrayLengthInBytes = data.length * 8;
        if (paletteIndexStorage) {
            final int[] unpacked = unpackIndexes(data, wordSize, palette.length,
                    expectedPackedDataArrayLengthInBytes == dataArrayLengthInBytes);
            buildPaletteIndexView(palette, unpacked);
            return;
        }
        if (compactIndexes != null) {
            if (palette.length <= MAX_COMPACT_PALETTE) {
                final int[] unpacked = unpackIndexes(data, wordSize, palette.length,
                        expectedPackedDataArrayLengthInBytes == dataArrayLengthInBytes);
                for (int i = 0; i < arraySize; i++) {
                    if (unpacked[i] >= palette.length) {
                        throw new ArrayIndexOutOfBoundsException("Palette index " + unpacked[i] + " out of bounds for length " + palette.length);
                    }
                    compactIndexes[i] = (byte) unpacked[i];
                }
                compactPalette = Arrays.copyOf(palette, Math.max(palette.length, 1));
                return;
            }
            expandCompactValues();
        }
        // The per-long Java loop is faster than JNI for non-straddling arrays on the measured fixture.
        if ((wordSize == 4 || dataArrayLengthInBytes == expectedPackedDataArrayLengthInBytes)
                && Native.isExportEnabled() && NativeLoader.areSlicesAvailable()) {
            final int[] nativeIndexes = NativeSlices.unpackArrayCube(
                    data, arraySize, wordSize, palette.length);
            if (nativeIndexes != null) {
                for (int i = 0; i < arraySize; i++) {
                    values[i] = palette[nativeIndexes[i]];
                }
                return;
            }
        }
        if (wordSize == 4) {
            // Optimised special case
            for (int w = 0; w < arraySize; w += 16) {
                final long arrayValue = data[w >> 4];
                values[w]      = palette[(int) (arrayValue  & 0x000000000000000fL)];
                values[w +  1] = palette[(int) ((arrayValue & 0x00000000000000f0L) >>   4)];
                values[w +  2] = palette[(int) ((arrayValue & 0x0000000000000f00L) >>   8)];
                values[w +  3] = palette[(int) ((arrayValue & 0x000000000000f000L) >>  12)];
                values[w +  4] = palette[(int) ((arrayValue & 0x00000000000f0000L) >>  16)];
                values[w +  5] = palette[(int) ((arrayValue & 0x0000000000f00000L) >>  20)];
                values[w +  6] = palette[(int) ((arrayValue & 0x000000000f000000L) >>  24)];
                values[w +  7] = palette[(int) ((arrayValue & 0x00000000f0000000L) >>  28)];
                values[w +  8] = palette[(int) ((arrayValue & 0x0000000f00000000L) >>  32)];
                values[w +  9] = palette[(int) ((arrayValue & 0x000000f000000000L) >>  36)];
                values[w + 10] = palette[(int) ((arrayValue & 0x00000f0000000000L) >>  40)];
                values[w + 11] = palette[(int) ((arrayValue & 0x0000f00000000000L) >>  44)];
                values[w + 12] = palette[(int) ((arrayValue & 0x000f000000000000L) >>  48)];
                values[w + 13] = palette[(int) ((arrayValue & 0x00f0000000000000L) >>  52)];
                values[w + 14] = palette[(int) ((arrayValue & 0x0f00000000000000L) >>  56)];
                values[w + 15] = palette[(int) ((arrayValue & 0xf000000000000000L) >>> 60)];
            }
        } else if (dataArrayLengthInBytes != expectedPackedDataArrayLengthInBytes) {
            // A weird format where the values are packed per long (leaving bits unused). Unpack each long individually
            final long mask = (long) (Math.pow(2, wordSize)) - 1;
            final int bitsInUse = (64 / wordSize) * wordSize;
            int materialIndex = 0;
            outer:
            for (long packedData: data) {
                for (int offset = 0; offset < bitsInUse; offset += wordSize) {
                    values[materialIndex++] = palette[(int) ((packedData & (mask << offset)) >>> offset)];
                    if (materialIndex >= arraySize) {
                        // The last long was not fully used
                        break outer;
                    }
                }
            }
        } else {
            final BitSet bitSet = BitSet.valueOf(data);
            for (int w = 0; w < arraySize; w++) {
                final int wordOffset = w * wordSize;
                int index = 0;
                for (int b = 0; b < wordSize; b++) {
                    index |= bitSet.get(wordOffset + b) ? 1 << b : 0;
                }
                values[w] = palette[index];
            }
        }
    }

    public T getValue(int x, int y, int z) {
        return getValueAtIndex(offset(x, y, z));
    }

    /** Reads the x-fast linear storage without creating a coordinate tuple. */
    public T getValueAtIndex(int index) {
        if ((index < 0) || (index >= arraySize)) {
            throw new IndexOutOfBoundsException("index " + index);
        }
        if (values != null) {
            return values[index];
        } else if (compactIndexes != null) {
            return compactPalette[compactIndexes[index] & 0xff];
        } else {
            return indexedPalette[paletteIndexes[index]];
        }
    }

    /** Whether this cube stores palette indexes as its primary value representation. */
    public boolean hasPaletteIndexStorage() {
        return paletteIndexes != null;
    }

    /**
     * Return the canonical palette-index storage for a bulk updater, or
     * {@code null} when this cube uses object storage. Mutations through the
     * returned array are immediately visible to reads and serialization when
     * palette-index storage is enabled. Callers must reserve every output
     * value first and must not retain the array beyond the owning chunk's
     * lifetime.
     */
    public int[] getPaletteIndexesForBulkUpdate() {
        return paletteIndexes;
    }

    /**
     * Add or find a value in the canonical palette for a bulk updater.
     * Returns {@code -1} when this cube does not use palette-index storage.
     */
    public int ensurePaletteIndexForBulkUpdate(T value) {
        return (paletteIndexes != null) ? paletteIndexFor(value) : -1;
    }

    /** Copies the cube's current palette indices into caller-owned storage. */
    public void copyPaletteIndexesTo(int[] target, int targetOffset) {
        if (paletteIndexes == null) {
            throw new IllegalStateException("This cube has no palette-index view");
        }
        if ((targetOffset < 0) || (targetOffset > target.length - paletteIndexes.length)) {
            throw new IndexOutOfBoundsException("targetOffset " + targetOffset);
        }
        System.arraycopy(paletteIndexes, 0, target, targetOffset, paletteIndexes.length);
    }

    /** The number of values in the compact palette, or {@code -1} if this cube does not keep its values that way. */
    public int getCompactPaletteSize() {
        return (compactIndexes != null) ? compactPalette.length : -1;
    }

    /** A value of the compact palette, which may be {@code null}; see {@link #getCompactPaletteSize()}. */
    public T getCompactPaletteValue(int index) {
        if ((compactIndexes == null) || (index < 0) || (index >= compactPalette.length)) {
            throw new IndexOutOfBoundsException("compact palette index " + index);
        }
        return compactPalette[index];
    }

    /**
     * Copies the one-byte compact palette indexes, in x-fast storage order, to {@code target} at {@code offset}; see
     * {@link #getCompactPaletteSize()}.
     */
    public void copyCompactIndexesTo(java.nio.ByteBuffer target, int offset) {
        if (compactIndexes == null) {
            throw new IllegalStateException("This cube does not keep its values in compact form");
        }
        target.put(offset, compactIndexes);
    }

    /** The compact palette index of one value, in x-fast storage order; see {@link #getCompactPaletteSize()}. */
    public int getCompactIndex(int index) {
        return compactIndexes[index] & 0xff;
    }

    public int getPaletteIndexCount() {
        return (indexedPalette != null) ? indexedPalette.length : 0;
    }

    public T getPaletteValue(int index) {
        if ((indexedPalette == null) || (index < 0) || (index >= indexedPalette.length)) {
            throw new IndexOutOfBoundsException("palette index " + index);
        }
        return indexedPalette[index];
    }

    private void buildPaletteIndexView(T[] sourcePalette, int[] sourceIndexes) {
        indexedPalette = Arrays.copyOf(sourcePalette, sourcePalette.length);
        indexedPaletteLookup = new IdentityHashMap<>(sourcePalette.length * 2);
        for (int i = 0; i < sourcePalette.length; i++) {
            indexedPaletteLookup.putIfAbsent(sourcePalette[i], i);
        }
        paletteIndexes = sourceIndexes;
    }

    @SuppressWarnings("unchecked")
    private void buildEmptyPaletteIndexView() {
        indexedPalette = (T[]) Array.newInstance(type, 1);
        indexedPaletteLookup = new IdentityHashMap<>();
        indexedPaletteLookup.put(null, 0);
        paletteIndexes = new int[arraySize];
    }

    private int paletteIndexFor(T value) {
        if (reuseLastPaletteIndex && (value == lastPaletteValue) && (lastPaletteIndex >= 0)) {
            return lastPaletteIndex;
        }
        Integer index = indexedPaletteLookup.get(value);
        if (index == null) {
            index = indexedPalette.length;
            indexedPalette = Arrays.copyOf(indexedPalette, index + 1);
            indexedPalette[index] = value;
            indexedPaletteLookup.put(value, index);
        }
        if (reuseLastPaletteIndex) {
            lastPaletteValue = value;
            lastPaletteIndex = index;
        }
        return index;
    }

    public void setValue(int x, int y, int z, T value) {
        final int index = offset(x, y, z);
        if (compactIndexes != null) {
            final int compactIndex = compactIndexFor(value);
            if (compactIndex >= 0) {
                compactIndexes[index] = (byte) compactIndex;
                return;
            }
            expandCompactValues();
        }
        if (values != null) {
            values[index] = value;
        }
        if (paletteIndexes != null) {
            paletteIndexes[index] = paletteIndexFor(value);
        }
    }

    /**
     * Set the values from {@code (x, y, fromZ)} to {@code (x, y, toZ)} inclusive to {@code value}, as that many calls
     * of {@link #setValue(int, int, int, Object)} would, looking the value up in the palette only once.
     */
    public void setValues(int x, int y, int fromZ, int toZ, T value) {
        if (fromZ > toZ) {
            return;
        }
        final int first = offset(x, y, fromZ), last = offset(x, y, toZ), step = 1 << (bitsPerCoordinate << 1);
        if (compactIndexes != null) {
            final int compactIndex = compactIndexFor(value);
            if (compactIndex >= 0) {
                for (int index = first; index <= last; index += step) {
                    compactIndexes[index] = (byte) compactIndex;
                }
                return;
            }
            expandCompactValues();
        }
        if (values != null) {
            for (int index = first; index <= last; index += step) {
                values[index] = value;
            }
        }
        if (paletteIndexes != null) {
            final int paletteIndex = paletteIndexFor(value);
            for (int index = first; index <= last; index += step) {
                paletteIndexes[index] = paletteIndex;
            }
        }
    }

    /**
     * The index of this exact instance in the compact palette, adding it if there is room, or {@code -1} if the
     * palette is full.
     */
    private int compactIndexFor(T value) {
        if ((value == lastCompactValue) && (lastCompactIndex >= 0)) {
            return lastCompactIndex;
        }
        final int size = compactPalette.length;
        int index = -1;
        for (int i = 0; i < size; i++) {
            if (compactPalette[i] == value) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            if (size == MAX_COMPACT_PALETTE) {
                return -1;
            }
            compactPalette = Arrays.copyOf(compactPalette, size + 1);
            compactPalette[size] = value;
            index = size;
        }
        lastCompactValue = value;
        lastCompactIndex = index;
        return index;
    }

    /** Switch from the compact form to one reference per value, for good. */
    @SuppressWarnings("unchecked")
    private void expandCompactValues() {
        final T[] expanded = (T[]) Array.newInstance(type, arraySize);
        for (int i = 0; i < arraySize; i++) {
            expanded[i] = compactPalette[compactIndexes[i] & 0xff];
        }
        values = expanded;
        compactIndexes = null;
        compactPalette = null;
        lastCompactValue = null;
        lastCompactIndex = -1;
    }

    /** Copies the cube's linear x-fast storage to caller-owned scratch space. */
    public void copyValuesTo(T[] target, int targetOffset) {
        if ((targetOffset < 0) || (targetOffset > target.length - arraySize)) {
            throw new IndexOutOfBoundsException("targetOffset " + targetOffset);
        }
        if (values != null) {
            System.arraycopy(values, 0, target, targetOffset, arraySize);
        } else if (compactIndexes != null) {
            for (int i = 0; i < arraySize; i++) {
                target[targetOffset + i] = compactPalette[compactIndexes[i] & 0xff];
            }
        } else {
            for (int i = 0; i < arraySize; i++) {
                target[targetOffset + i] = indexedPalette[paletteIndexes[i]];
            }
        }
    }

    @SuppressWarnings("unchecked")
    public void fill(T value) {
        if (compactIndexes != null) {
            compactPalette = (T[]) Array.newInstance(type, 1);
            compactPalette[0] = value;
            Arrays.fill(compactIndexes, (byte) 0);
            lastCompactValue = value;
            lastCompactIndex = 0;
        }
        if (values != null) {
            Arrays.fill(values, value);
        }
        if (paletteIndexes != null) {
            Arrays.fill(paletteIndexes, paletteIndexFor(value));
        }
    }

    public boolean isEmpty() {
        for (int i = 0; i < arraySize; i++) {
            if (getValueAtIndex(i) != null) {
                return false;
            }
        }
        return true;
    }

    /**
     * Pack the data into a palette and a {@code long} array. {@code null} values are not replaced and if any of the
     * values are {@code null}, the palette will contain a {@code null} entry.
     *
     * @return The packed data.
     */
    public PackedData pack() {
        return pack(null);
    }

    /**
     * Pack the data into a palette and a {@code long} array.
     *
     * @param nullSubstitute The value to replace {@code null} values with, if any. May be {@code null}, in which case
     *                       one of the palette entries may be {@code null}.
     * @return The packed data.
     */
    @SuppressWarnings("unchecked") // Guaranteed by Java library
    public PackedData pack(T nullSubstitute) {
        if (paletteIndexStorage) {
            return packFromPaletteIndexes(paletteIndexes, indexedPalette, nullSubstitute);
        } else if (compactIndexes != null) {
            return packFromCompactIndexes(nullSubstitute);
        }
        // Create the palette. We have to do this first, because otherwise we don't know how many bits the indices will
        // be and therefore how big to make the data array
        final Map<T, Integer> reversePalette = new HashMap<>();
        final List<T> palette = new ArrayList<>();
        // Runs of the same instance are common, so a run reuses the index of its first value instead of hashing every
        // value; equal values map to the same index either way
        final int[] paletteIndices = new int[arraySize];
        T previousValue = null;
        int previousIndex = -1;
        for (int i = 0; i < values.length; i++) {
            final T value = substituteNull(values[i], nullSubstitute);
            if ((previousIndex < 0) || (value != previousValue)) {
                Integer paletteIndex = reversePalette.get(value);
                if (paletteIndex == null) {
                    paletteIndex = palette.size();
                    reversePalette.put(value, paletteIndex);
                    palette.add(value);
                }
                previousValue = value;
                previousIndex = paletteIndex;
            }
            paletteIndices[i] = previousIndex;
        }

        // Create the data array and fill it, using the appropriate length palette indices so that it just fits
        final int paletteIndexSize = Math.max((int) Math.ceil(Math.log(palette.size()) / Math.log(2)), minimumWordSize);
        if (Native.isExportEnabled() && NativeLoader.areSlicesAvailable()) {
            final long[] nativeData = NativeSlices.packArrayCube(paletteIndices, paletteIndexSize, straddleLongs);
            if (nativeData != null) {
                return new PackedData(nativeData, palette.toArray((T[]) Array.newInstance(type, palette.size())));
            }
        }
        final long[] data;
        if ((paletteIndexSize == 4) && ((values.length % 16) == 0)) {
            // Optimised special case
            data = new long[values.length >> 4];
            for (int i = 0; i < values.length; i += 16) {
                data[i >> 4] =
                               paletteIndices[i]
                    |         (paletteIndices[i +  1]  <<  4)
                    |         (paletteIndices[i +  2]  <<  8)
                    |         (paletteIndices[i +  3]  << 12)
                    |         (paletteIndices[i +  4]  << 16)
                    |         (paletteIndices[i +  5]  << 20)
                    |         (paletteIndices[i +  6]  << 24)
                    | ((long) (paletteIndices[i +  7]) << 28)
                    | ((long) (paletteIndices[i +  8]) << 32)
                    | ((long) (paletteIndices[i +  9]) << 36)
                    | ((long) (paletteIndices[i + 10]) << 40)
                    | ((long) (paletteIndices[i + 11]) << 44)
                    | ((long) (paletteIndices[i + 12]) << 48)
                    | ((long) (paletteIndices[i + 13]) << 52)
                    | ((long) (paletteIndices[i + 14]) << 56)
                    | ((long) (paletteIndices[i + 15]) << 60);
            }
        } else {
            if (straddleLongs) {
                final BitSet dataBits = new BitSet(arraySize * paletteIndexSize);
                for (int i = 0; i < arraySize; i++) {
                    final int offset = i * paletteIndexSize;
                    final int index = paletteIndices[i];
                    for (int j = 0; j < paletteIndexSize; j++) {
                        if ((index & (1 << j)) != 0) {
                            dataBits.set(offset + j);
                        }
                    }
                }
                final long[] dataArray = dataBits.toLongArray();
                // Pad with zeros if necessary TODOMC118 why?
                final int requiredLength = 64 * paletteIndexSize; // TODOMC118 where does this 64 come from?
                if (dataArray.length != requiredLength) {
                    final long[] expandedArray = new long[requiredLength];
                    System.arraycopy(dataArray, 0, expandedArray, 0, dataArray.length);
                    data = expandedArray;
                } else {
                    data = dataArray;
                }
            } else {
                final int wordsPerLong = 64 / paletteIndexSize;
                final int dataSize = arraySize / wordsPerLong + (((arraySize % wordsPerLong) == 0) ? 0 : 1); // Round up
                final BitSet dataBits = new BitSet(dataSize * 64);
                for (int i = 0; i < arraySize; i++) {
                    final int offset = (i / wordsPerLong) * 64 + (i % wordsPerLong) * paletteIndexSize;
                    final int index = paletteIndices[i];
                    for (int j = 0; j < paletteIndexSize; j++) {
                        if ((index & (1 << j)) != 0) {
                            dataBits.set(offset + j);
                        }
                    }
                }
                final long[] dataArray = dataBits.toLongArray();
                if (dataArray.length == dataSize) {
                    data = dataArray;
                } else {
                    // If the last bits of the BitSet are zero, toLongArray() does not return those longs, but
                    // Minecraft can't handle that
                    data = Arrays.copyOf(dataArray, dataSize);
                }
            }
        }
        return new PackedData(data, palette.toArray((T[]) Array.newInstance(type, palette.size())));
    }

    private int offset(int x, int y, int z) {
        return x | ((y | (z << bitsPerCoordinate)) << bitsPerCoordinate);
    }

    private PackedData packFromPaletteIndexes(int[] sourceIndexes, T[] sourcePalette, T nullSubstitute) {
        final PaletteRemap remap = new PaletteRemap(sourcePalette, nullSubstitute);
        final int[] packedIndexes = new int[arraySize];
        for (int i = 0; i < arraySize; i++) {
            packedIndexes[i] = remap.indexOf(sourceIndexes[i]);
        }
        return packIndexes(packedIndexes, remap);
    }

    @SuppressWarnings("unchecked") // The palette uses this cube's declared runtime component type.
    private PackedData packFromCompactIndexes(T nullSubstitute) {
        final PaletteRemap remap = new PaletteRemap(compactPalette, nullSubstitute);
        final byte[] sourceIndexes = compactIndexes;
        if (! straddleLongs) {
            // The packed palette is at most as large as the compact one, and nearly always needs as many bits per
            // index, so the indexes can be packed in the same pass that collects the palette
            final int bits = bitsFor(compactPalette.length);
            final long[] data;
            if ((bits == 4) && ((arraySize % 16) == 0)) {
                data = new long[arraySize >> 4];
                for (int i = 0; i < arraySize; i += 16) {
                    long word = 0;
                    for (int j = 0; j < 16; j++) {
                        word |= (long) remap.indexOf(sourceIndexes[i + j] & 0xff) << (j * 4);
                    }
                    data[i >> 4] = word;
                }
            } else {
                final int perLong = 64 / bits;
                data = new long[(arraySize + perLong - 1) / perLong];
                for (int word = 0, i = 0; i < arraySize; word++) {
                    long value = 0;
                    for (int shift = 0; (shift < perLong * bits) && (i < arraySize); shift += bits, i++) {
                        value |= (long) remap.indexOf(sourceIndexes[i] & 0xff) << shift;
                    }
                    data[word] = value;
                }
            }
            if (bitsFor(remap.palette.size()) == bits) {
                return new PackedData(data, remap.palette.toArray((T[]) Array.newInstance(type, remap.palette.size())));
            }
        }
        final int[] packedIndexes = new int[arraySize];
        for (int i = 0; i < arraySize; i++) {
            packedIndexes[i] = remap.indexOf(sourceIndexes[i] & 0xff);
        }
        return packIndexes(packedIndexes, remap);
    }

    /** Pack indexes into the palette of {@code remap}, using as few bits per index as it allows. */
    @SuppressWarnings("unchecked") // The palette uses this cube's declared runtime component type.
    private PackedData packIndexes(int[] packedIndexes, PaletteRemap remap) {
        final List<T> palette = remap.palette;
        final int bits = bitsFor(palette.size());
        final T[] packedPalette = palette.toArray((T[]) Array.newInstance(type, palette.size()));
        return new PackedData(packBits(packedIndexes, bits), packedPalette);
    }

    /** The number of bits per index for a palette of {@code size} entries. */
    private int bitsFor(int size) {
        return Math.max((int) Math.ceil(Math.log(size) / Math.log(2)), minimumWordSize);
    }

    /**
     * Write {@code indexes} into longs, {@code bits} bits each, starting with the least significant bits. Unless
     * indexes may straddle two longs, the bits of a long that are too few for another index stay zero.
     */
    private long[] packBits(int[] indexes, int bits) {
        final int count = indexes.length;
        if ((bits == 4) && ((count % 16) == 0)) {
            final long[] data = new long[count >> 4];
            for (int i = 0; i < count; i += 16) {
                long word = 0;
                for (int j = 0; j < 16; j++) {
                    word |= (long) indexes[i + j] << (j * 4);
                }
                data[i >> 4] = word;
            }
            return data;
        } else if (straddleLongs) {
            final long[] data = new long[(int) (((long) count * bits + 63) >> 6)];
            for (int i = 0; i < count; i++) {
                final long offset = (long) i * bits;
                final int word = (int) (offset >> 6), shift = (int) (offset & 63);
                data[word] |= (long) indexes[i] << shift;
                if (shift + bits > 64) {
                    data[word + 1] |= (long) indexes[i] >>> (64 - shift);
                }
            }
            // The data of a complete section always spans 64 longs per bit
            return Arrays.copyOf(data, 64 * bits);
        } else {
            final int perLong = 64 / bits;
            final long[] data = new long[(count + perLong - 1) / perLong];
            for (int word = 0, i = 0; i < count; word++) {
                long value = 0;
                for (int shift = 0; (shift < perLong * bits) && (i < count); shift += bits, i++) {
                    value |= (long) indexes[i] << shift;
                }
                data[word] = value;
            }
            return data;
        }
    }

    /**
     * Maps the indexes of a source palette onto a palette of the values in order of first use, in which equal values
     * share one entry and {@code null} is replaced.
     */
    private final class PaletteRemap {
        PaletteRemap(T[] source, T nullSubstitute) {
            this.source = source;
            this.nullSubstitute = nullSubstitute;
            remap = new int[source.length];
            Arrays.fill(remap, -1);
            reverse = new HashMap<>(source.length * 2);
            palette = new ArrayList<>(source.length);
        }

        int indexOf(int sourceIndex) {
            final int index = remap[sourceIndex];
            return (index >= 0) ? index : add(sourceIndex);
        }

        private int add(int sourceIndex) {
            final T value = (source[sourceIndex] != null) ? source[sourceIndex] : nullSubstitute;
            Integer index = reverse.get(value);
            if (index == null) {
                index = palette.size();
                reverse.put(value, index);
                palette.add(value);
            }
            remap[sourceIndex] = index;
            return index;
        }

        private final T[] source;
        private final T nullSubstitute;
        private final int[] remap;
        private final Map<T, Integer> reverse;
        final List<T> palette;
    }

    private int[] unpackIndexes(long[] data, int bits, int paletteLength, boolean straddles) {
        if ((bits == 4 || straddles) && Native.isExportEnabled() && NativeLoader.areSlicesAvailable()) {
            final int[] nativeIndexes = NativeSlices.unpackArrayCube(data, arraySize, bits, paletteLength);
            if (nativeIndexes != null) {
                return nativeIndexes;
            }
        }
        final int[] result = new int[arraySize];
        if (bits == 4) {
            for (int i = 0; i < arraySize; i += 16) {
                final long word = data[i >> 4];
                for (int j = 0; j < 16; j++) {
                    result[i + j] = (int) ((word >>> (j * 4)) & 0xf);
                }
            }
        } else if (!straddles) {
            final int perLong = 64 / bits;
            final long mask = (1L << bits) - 1L;
            for (int i = 0; i < arraySize; i++) {
                result[i] = (int) ((data[i / perLong] >>> ((i % perLong) * bits)) & mask);
            }
        } else {
            final BitSet source = BitSet.valueOf(data);
            for (int i = 0; i < arraySize; i++) {
                final int bitOffset = i * bits;
                int index = 0;
                for (int b = 0; b < bits; b++) {
                    if (source.get(bitOffset + b)) {
                        index |= 1 << b;
                    }
                }
                result[i] = index;
            }
        }
        return result;
    }

    private T substituteNull(T value, T nullSubstitute) {
        return (value == null) ? nullSubstitute : value;
    }

    private final Class<T> type;
    private final int arraySize, minimumWordSize, bitsPerCoordinate;
    private final boolean straddleLongs;
    /** One reference per value, unless the values are in compact or palette index form. */
    private T[] values;
    /**
     * The compact form, used while the cube holds at most {@link #MAX_COMPACT_PALETTE} distinct instances: one byte
     * per value indexing a palette of the exact instances stored, a quarter of the size of one reference per value.
     */
    private byte[] compactIndexes;
    private T[] compactPalette;
    private T lastCompactValue;
    private int lastCompactIndex = -1;
    private final boolean paletteIndexStorage;
    private final boolean reuseLastPaletteIndex = Boolean.parseBoolean(
            System.getProperty("welt.packedArrayCube.reuseLastPaletteIndex", "true"));
    private int[] paletteIndexes;
    private T[] indexedPalette;
    private Map<T, Integer> indexedPaletteLookup;
    private T lastPaletteValue;
    private int lastPaletteIndex = -1;

    private static final int MAX_COMPACT_PALETTE = 256;

    public class PackedData {
        public PackedData(long[] data, T[] palette) {
            this.data = data;
            this.palette = palette;
        }

        public final long[] data;
        public final T[] palette;
    }
}
