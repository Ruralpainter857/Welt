package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.Layer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.Predicate;

/**
 * A byte layer map of a tile with some of its grids held in compact native storage.
 *
 * <p>The map instance itself is kept, with the parked grids replaced by a placeholder, and the grids are put
 * back into the same instance on restore. That keeps its iteration order (which determines the order in which layers
 * are reported and processed) and its serialized form exactly as they were. Nobody may read the map while it is
 * parked.
 *
 * <p>As long as the restored grids are only read, the parked copies can be kept (see {@link #restoreCopy()}) and the
 * map parked again for free with {@link #repark()}.
 *
 * <p>Instances are not thread safe; their owners guard them with their own lock.
 */
final class ParkedLayerMap {
    private ParkedLayerMap(Map<Layer, ByteGrid> map, Map<Layer, ParkedPlane> planes) {
        this.map = map;
        this.planes = planes;
    }

    /**
     * Park the grids of {@code map} for which {@code keep} is {@code false}.
     *
     * @return The parked map, or {@code null} if nothing could be parked, in which case the map is unchanged.
     */
    static ParkedLayerMap park(Map<Layer, ByteGrid> map, Predicate<ByteGrid> keep) {
        Map<Layer, ParkedPlane> planes = null;
        for (Map.Entry<Layer, ByteGrid> entry: map.entrySet()) {
            final ByteGrid values = entry.getValue();
            if (keep.test(values)) {
                continue;
            }
            final ParkedPlane plane = ParkedPlane.park(values);
            if (plane != null) {
                if (planes == null) {
                    planes = new HashMap<>();
                }
                planes.put(entry.getKey(), plane);
            }
        }
        if (planes == null) {
            return null;
        }
        for (Layer layer: planes.keySet()) {
            // Replacing the value of an existing key is not a structural change of the map
            map.put(layer, PLACEHOLDER);
        }
        return new ParkedLayerMap(map, planes);
    }

    /** Put the parked grids back, release the native storage and return the original map instance. */
    Map<Layer, ByteGrid> restore() {
        restoreCopy();
        release();
        return map;
    }

    /** Put copies of the parked grids back and return the original map instance, keeping the native storage. */
    Map<Layer, ByteGrid> restoreCopy() {
        for (Map.Entry<Layer, ParkedPlane> entry: planes.entrySet()) {
            map.put(entry.getKey(), (ByteGrid) entry.getValue().copy());
        }
        return map;
    }

    /**
     * Drop the restored grids again; only allowed while they have not been modified since {@link #restoreCopy()}.
     * Layers removed from the map in the meantime (as {@link Tile#prepareForSaving()} does with layers holding only
     * default values) stay removed.
     */
    void repark() {
        for (Iterator<Map.Entry<Layer, ParkedPlane>> i = planes.entrySet().iterator(); i.hasNext(); ) {
            final Map.Entry<Layer, ParkedPlane> entry = i.next();
            if (map.containsKey(entry.getKey())) {
                map.put(entry.getKey(), PLACEHOLDER);
            } else {
                entry.getValue().release();
                i.remove();
            }
        }
    }

    /**
     * The values of one layer, decoded into a reusable buffer of the current thread if it is parked (see
     * {@link ParkedPlane#peek()}), without restoring the map.
     *
     * @return The values, or {@code null} if the map does not hold the layer.
     */
    ByteGrid peek(Layer layer) {
        final ByteGrid values = map.get(layer);
        if (values == PLACEHOLDER) {
            return (ByteGrid) planes.get(layer).peek();
        }
        return values;
    }

    /**
     * The map instance, with a placeholder instead of the values of each parked layer, for its layers, their order and
     * its class. It must not be modified.
     */
    Map<Layer, ByteGrid> map() {
        return map;
    }

    /** Free the native storage. */
    void release() {
        for (ParkedPlane plane: planes.values()) {
            plane.release();
        }
    }

    private final Map<Layer, ByteGrid> map;
    private final Map<Layer, ParkedPlane> planes;

    /** Stands for the values of a parked layer; never read. */
    private static final ByteGrid PLACEHOLDER = ByteGrid.zeroed(ByteGrid.PACKED);
}
