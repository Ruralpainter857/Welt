package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.nativeapi.NativeTileStore;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * The bit layer map of a tile with the values of its per block bit layers held in compact native storage, one cell per
 * block, where runs of set or clear blocks take next to nothing. Bit per chunk layers, which hold 64 bits, stay where
 * they are.
 *
 * <p>The map instance itself is kept, with the parked values replaced by an empty placeholder, and the values are put
 * back into the same instance on restore, which keeps its iteration order and its serialized form as they were. Every
 * restored value is a bit set of the capacity the parked one had, so that it is serialized exactly as before. Nobody
 * may read the map while it is parked.
 *
 * <p>As long as the restored values are only read, the parked copies can be kept (see {@link #restoreCopy()}) and the
 * map parked again for free with {@link #repark()}.
 *
 * <p>Detached instances (see {@link #parkDetached(Map)}) leave the map they were made from alone and hand out a new map
 * on every {@link #restoreDetached()}, so that maps others may still be reading are never changed in place.
 *
 * <p>Instances are not thread safe; their owners guard them with their own lock.
 */
final class ParkedBitLayers {
    private ParkedBitLayers(Map<Layer, BitSet> map, Map<Layer, Parked> parked) {
        this.map = map;
        this.parked = parked;
    }

    /**
     * Park the values of the per block bit layers of {@code map}.
     *
     * @return The parked map, or {@code null} if nothing could be parked, in which case the map is unchanged.
     */
    static ParkedBitLayers park(Map<Layer, BitSet> map) {
        Map<Layer, Parked> parked = null;
        for (Map.Entry<Layer, BitSet> entry: map.entrySet()) {
            final BitSet bits = entry.getValue();
            if ((entry.getKey().getDataSize() != Layer.DataSize.BIT) || (bits.length() > NativeTileStore.CELLS)) {
                continue;
            }
            final ParkedPlane plane = ParkedPlane.park(toCells(bits));
            if (plane != null) {
                if (parked == null) {
                    parked = new HashMap<>();
                }
                parked.put(entry.getKey(), new Parked(plane, bits.size()));
            }
        }
        if (parked == null) {
            return null;
        }
        for (Layer layer: parked.keySet()) {
            // Replacing the value of an existing key is not a structural change of the map
            map.put(layer, PLACEHOLDER);
        }
        return new ParkedBitLayers(map, parked);
    }

    /**
     * Park the values of the per block bit layers of {@code map} without changing it: the parked instance keeps its own
     * copy of the map, and is only to be read through {@link #restoreDetached()}, {@link #peek(Layer)} and
     * {@link #map()}.
     *
     * @return The parked map, or {@code null} if nothing could be parked.
     */
    static ParkedBitLayers parkDetached(Map<Layer, BitSet> map) {
        final ParkedBitLayers parked = park(new HashMap<>(map));
        if (parked != null) {
            for (Map.Entry<Layer, BitSet> entry: parked.map.entrySet()) {
                if (entry.getValue() != PLACEHOLDER) {
                    entry.setValue((BitSet) entry.getValue().clone());
                }
            }
        }
        return parked;
    }

    /** A new map with the layers of the parked one and copies of their values, keeping the native storage. */
    Map<Layer, BitSet> restoreDetached() {
        final Map<Layer, BitSet> copy = new HashMap<>(map.size());
        for (Map.Entry<Layer, BitSet> entry: map.entrySet()) {
            final BitSet bits = entry.getValue();
            if (bits == PLACEHOLDER) {
                final Parked values = parked.get(entry.getKey());
                copy.put(entry.getKey(), values.bits((byte[]) values.plane.peek()));
            } else {
                copy.put(entry.getKey(), (BitSet) bits.clone());
            }
        }
        return copy;
    }

    /** Put the parked values back, release the native storage and return the original map instance. */
    Map<Layer, BitSet> restore() {
        restoreCopy();
        release();
        return map;
    }

    /** Put copies of the parked values back and return the original map instance, keeping the native storage. */
    Map<Layer, BitSet> restoreCopy() {
        for (Map.Entry<Layer, Parked> entry: parked.entrySet()) {
            map.put(entry.getKey(), entry.getValue().bits((byte[]) entry.getValue().plane.peek()));
        }
        return map;
    }

    /**
     * Drop the restored values again; only allowed while they have not been modified since {@link #restoreCopy()}.
     * Layers removed from the map in the meantime stay removed.
     */
    void repark() {
        for (Iterator<Map.Entry<Layer, Parked>> i = parked.entrySet().iterator(); i.hasNext(); ) {
            final Map.Entry<Layer, Parked> entry = i.next();
            if (map.containsKey(entry.getKey())) {
                map.put(entry.getKey(), PLACEHOLDER);
            } else {
                entry.getValue().plane.release();
                i.remove();
            }
        }
    }

    /**
     * The values of one layer, without restoring the map: a new bit set decoded from native storage if the layer is
     * parked.
     *
     * @return The values, or {@code null} if the map does not hold the layer.
     */
    BitSet peek(Layer layer) {
        final BitSet bits = map.get(layer);
        if (bits == PLACEHOLDER) {
            final Parked values = parked.get(layer);
            return values.bits((byte[]) values.plane.peek());
        }
        return bits;
    }

    /**
     * The map instance, with a placeholder instead of the values of each parked layer, for its layers and their order.
     * It must not be modified.
     */
    Map<Layer, BitSet> map() {
        return map;
    }

    /** Free the native storage. */
    void release() {
        for (Parked values: parked.values()) {
            values.plane.release();
        }
    }

    /** One cell per block, 1 where the bit is set. */
    private static byte[] toCells(BitSet bits) {
        final byte[] cells = new byte[NativeTileStore.CELLS];
        for (int bit = bits.nextSetBit(0); bit >= 0; bit = bits.nextSetBit(bit + 1)) {
            cells[bit] = 1;
        }
        return cells;
    }

    /** The parked values of one layer and the capacity of the bit set they came from. */
    private record Parked(ParkedPlane plane, int capacity) {
        BitSet bits(byte[] cells) {
            final long[] words = new long[NativeTileStore.CELLS / Long.SIZE];
            for (int cell = 0; cell < NativeTileStore.CELLS; cell++) {
                if (cells[cell] != 0) {
                    words[cell >> 6] |= 1L << cell;
                }
            }
            final BitSet bits = new BitSet(capacity);
            bits.or(BitSet.valueOf(words));
            return bits;
        }
    }

    private final Map<Layer, BitSet> map;
    private final Map<Layer, Parked> parked;

    private static final BitSet PLACEHOLDER = new BitSet(0);
}
