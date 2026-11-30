package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.Layer;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/** The bit layers of a tile as bit sets, which compare by value, for assertions. */
final class BitLayerContent {
    private BitLayerContent() {
        // Utility class
    }

    static Map<Layer, BitSet> of(Tile tile) {
        if (tile.bitLayerGrids == null) {
            return null;
        }
        final Map<Layer, BitSet> bitSets = new HashMap<>();
        tile.bitLayerGrids.forEach((layer, bits) -> bitSets.put(layer, bits.toBitSet()));
        return bitSets;
    }
}
