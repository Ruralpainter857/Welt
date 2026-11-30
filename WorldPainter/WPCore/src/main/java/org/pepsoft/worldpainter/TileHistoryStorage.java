package org.pepsoft.worldpainter;

import org.pepsoft.util.ObjectUtils;
import org.pepsoft.worldpainter.layers.Layer;

import java.lang.ref.WeakReference;
import java.util.*;

/**
 * Undo history storage for the grid buffers and the byte layer map of a {@link Tile}.
 *
 * <p>The {@link org.pepsoft.util.undo.UndoManager} copies a buffer once per history frame, the first time it is
 * edited after a save point, and keeps the previous version in the older frame. For raw arrays and maps that means a
 * complete copy of every touched buffer per frame, and a copy of <em>all</em> byte layers of a tile when only one of
 * them is painted. The versions in this class change what is retained, not how the tile reads or writes its data:
 *
 * <ul>
 *     <li>{@link GridVersion}: while editable it holds the tile's array. When it becomes history (the next version is
 *     copied from it) it is converted to 64 immutable 16x16 pages, and pages equal to those of the previous history
 *     version of the same buffer are shared rather than stored again. Where the native plane store is available, a
 *     version without a predecessor, or one in which much of the grid changed (as after an operation on the whole
 *     world), is instead kept as a compact native base plane, and the versions following it store only the pages
 *     that differ from that base. A base is shared by reference, so each version still decodes on its own. Reading
 *     a history version (undo, redo, snapshots) assembles the array once and caches it weakly.
 *     <li>{@link LayerDataVersion}: copying it copies the map only; the layer arrays are shared with the previous
 *     version until the tile writes one of them, at which point only that layer is copied (see
 *     {@link #detachLayer(Object, Layer, ByteGrid, boolean)}). History versions that no longer share an array with the
 *     editable version store it as pages or on top of a compact native base plane, like grids.
 *     <li>{@link BitLayerDataVersion}: the per block bit layers of a history version, and of the editable version
 *     while its tile is idle, are kept in compact native storage, one cell per block.
 * </ul>
 *
 * <p>The versions are owned by the undo manager's frames and by snapshots only, and are released with them. No global
 * cache is involved. Setting the system property {@code welt.tileHistory.compact} to {@code false} makes the
 * {@code wrap} methods return the raw buffers, restoring the original history behaviour.
 */
final class TileHistoryStorage {
    private TileHistoryStorage() {
        // Utility class
    }

    /**
     * Wrap a grid array (short[], int[] or byte[] of one value per cell, or a {@link NativeGrid}) for the undo manager.
     */
    static Object wrapGrid(Object array, boolean shared) {
        return ENABLED ? new GridVersion(array, ! shared, null) : array;
    }

    /**
     * Wrap a parked grid plane, or an unmodified copy of it ({@code copy}, which may be {@code null}), for the undo
     * manager without restoring it. Only for use while compact history is {@link #ENABLED enabled}.
     */
    static Object wrapParkedGrid(ParkedPlane plane, Object copy) {
        final GridVersion version = new GridVersion(copy, true, null, plane.isGrid());
        version.parked = plane;
        return version;
    }

    /**
     * Wrap a parked byte layer map, or the unmodified copy of it ({@code copy}, which may be {@code null}), for the
     * undo manager without restoring it. Only for use while compact history is {@link #ENABLED enabled}.
     */
    static Object wrapParkedLayers(ParkedLayerMap layers, Map<Layer, ByteGrid> copy) {
        final LayerDataVersion version = new LayerDataVersion(copy, null);
        version.parkedLayers = layers;
        return version;
    }

    /**
     * Wrap the bit layers of a tile parked without an undo manager (see {@link ParkedBitLayers#park(Map)}), whose map
     * holds placeholders only and is not used by the tile any more, for the undo manager without restoring them. Only
     * for use while compact history is {@link #ENABLED enabled}.
     */
    static Object wrapParkedBitLayers(ParkedBitLayers layers) {
        final BitLayerDataVersion version = new BitLayerDataVersion(null);
        version.parked = layers;
        return version;
    }

    /** Whether the readable data of an undo buffer is an unmodified copy of a parked plane or layer map. */
    static boolean hasParkedCopy(Object buffer) {
        if (buffer instanceof GridVersion version) {
            return version.hasParkedCopy();
        } else if (buffer instanceof LayerDataVersion version) {
            return version.hasParkedCopy();
        } else if (buffer instanceof BitLayerDataVersion version) {
            return version.hasParkedCopy();
        } else {
            return false;
        }
    }

    /** Wrap the byte layer map of a tile for the undo manager. The map remains the tile's live map. */
    static Object wrapLayers(Map<Layer, ByteGrid> layerData) {
        return ENABLED ? new LayerDataVersion(layerData, null) : layerData;
    }

    /** Wrap the bit layer map of a tile for the undo manager. The map remains the tile's live map. */
    static Object wrapBitLayers(Map<Layer, BitGrid> bitLayerData) {
        return ENABLED ? new BitLayerDataVersion(bitLayerData) : bitLayerData;
    }

    /**
     * Move the editable array of a grid version into compact native storage while its tile is idle. The next read or
     * edit of the version restores it.
     *
     * @return {@code true} if the tile may drop its reference to the array of this buffer.
     */
    static boolean park(Object buffer) {
        return (buffer instanceof GridVersion version) && version.park();
    }

    /**
     * Move the byte layer arrays that the editable layer data version owns alone into compact native storage while
     * its tile is idle. Arrays still shared with history versions or with other tiles stay where they are.
     *
     * @return {@code true} if the tile may drop its reference to the layer map of this buffer.
     */
    static boolean parkLayers(Object buffer) {
        return (buffer instanceof LayerDataVersion version) && version.park();
    }

    /**
     * Move the per block bit layers of the editable bit layer version into compact native storage while its tile is
     * idle.
     *
     * @return {@code true} if the tile may drop its reference to the bit layer map of this buffer.
     */
    static boolean parkBitLayers(Object buffer) {
        return (buffer instanceof BitLayerDataVersion version) && version.park();
    }

    /**
     * The map of a bit layer buffer for its layers, without restoring parked layers; the values of parked layers are
     * placeholders.
     *
     * @return The map, which must not be modified.
     */
    @SuppressWarnings("unchecked") // Bit layer maps are the only maps under bit layer keys
    static Map<Layer, BitGrid> bitLayerMap(Object buffer) {
        return (buffer instanceof BitLayerDataVersion version) ? version.structure() : (Map<Layer, BitGrid>) buffer;
    }

    /**
     * The values of one layer of a bit layer buffer, for reading only, without restoring parked layers.
     *
     * @return The values, or {@code null} if the buffer does not hold the layer.
     */
    static BitGrid peekBitLayer(Object buffer, Layer layer) {
        return (buffer instanceof BitLayerDataVersion version) ? version.peek(layer) : bitLayerMap(buffer).get(layer);
    }

    /**
     * The map of a layer data buffer for its layers, their order and its class, without restoring parked layers or
     * assembling the history; the values of parked layers are placeholders.
     *
     * @return The map, which must not be modified, or {@code null} if it cannot be had that way.
     */
    @SuppressWarnings("unchecked") // Layer maps are the only maps in the history
    static Map<Layer, ByteGrid> layerMap(Object buffer) {
        if (buffer instanceof LayerDataVersion version) {
            return version.structure();
        } else if (buffer instanceof Map<?, ?> map) {
            return (Map<Layer, ByteGrid>) map;
        } else {
            return null;
        }
    }

    static boolean isLayerDataVersion(Object buffer) {
        return buffer instanceof LayerDataVersion;
    }

    /** The data of an undo buffer, for reading only. */
    @SuppressWarnings("unchecked")
    static <T> T read(Object buffer) {
        if (buffer instanceof GridVersion version) {
            return (T) version.read();
        } else if (buffer instanceof LayerDataVersion version) {
            return (T) version.read();
        } else if (buffer instanceof BitLayerDataVersion version) {
            return (T) version.read();
        } else {
            return (T) buffer;
        }
    }

    /**
     * The data of an undo buffer obtained from {@code getBufferForEditing()}, for writing. Grid arrays returned by this
     * method are private to the version; for layer maps, arrays may still be shared and must be passed through
     * {@link #detachLayer(Object, Layer, ByteGrid, boolean)} before being modified in place.
     */
    @SuppressWarnings("unchecked")
    static <T> T edit(Object buffer) {
        if (buffer instanceof GridVersion version) {
            return (T) version.edit();
        } else if (buffer instanceof LayerDataVersion version) {
            return (T) version.edit();
        } else if (buffer instanceof BitLayerDataVersion version) {
            return (T) version.edit();
        } else {
            return (T) buffer;
        }
    }

    /**
     * Get a layer array of the editable layer map that may be modified in place, copying it (and replacing it in the
     * map) if it is shared with a history version or is a globally shared uniform buffer.
     */
    static ByteGrid detachLayer(Object version, Layer layer, ByteGrid values, boolean globallyShared) {
        return ((LayerDataVersion) version).detach(layer, values, globallyShared);
    }

    /**
     * Record that layers were removed in place from the readable map of a layer data buffer (as
     * {@link Tile#prepareForSaving()} does for layers containing only default values), so that the removal persists
     * in the history version and is not undone when its map is assembled again.
     */
    static void layersRemoved(Object buffer, Collection<Layer> layers) {
        if (buffer instanceof LayerDataVersion version) {
            version.layersRemoved(layers);
        }
    }

    /** Diagnostics: the configuration. */
    static String describe() {
        return ENABLED ? "compact" : "compact-disabled";
    }

    /** Diagnostics: the readable content of an undo buffer. */
    static Object content(Object buffer) {
        return read(buffer);
    }

    static final boolean ENABLED = ! "false".equalsIgnoreCase(System.getProperty("welt.tileHistory.compact"));

    /** Below this many bytes of new pages a history version is never stored as a new base plane. */
    private static final int MIN_COMPACT_HISTORY_BYTES = 8 * 1024;

    /** One cell of a grid array, unsigned for byte and short cells. */
    static int cell(Object array, int index) {
        if (array instanceof IntGrid grid) {
            return grid.get(index);
        } else if (array instanceof ShortGrid grid) {
            return grid.get(index) & 0xffff;
        } else if (array instanceof ByteGrid grid) {
            return grid.get(index) & 0xff;
        } else if (array instanceof int[] ints) {
            return ints[index];
        } else if (array instanceof short[] shorts) {
            return shorts[index] & 0xffff;
        } else {
            return ((byte[]) array)[index] & 0xff;
        }
    }

    static final class GridVersion implements org.pepsoft.util.undo.Cloneable<GridVersion> {
        GridVersion(Object array, boolean owned, GridVersion parent) {
            this(array, owned, parent, array instanceof NativeGrid);
        }

        /**
         * @param grid Whether the tile keeps this buffer in a {@link NativeGrid}, which the version then hands out, while
         *     its history is kept in arrays like that of any other buffer.
         */
        GridVersion(Object array, boolean owned, GridVersion parent, boolean grid) {
            this.array = array;
            this.owned = owned;
            this.parent = (parent != null) ? new WeakReference<>(parent) : null;
            this.grid = grid;
        }

        synchronized Object read() {
            if ((parked != null) && (array == null)) {
                array = parked.copy();
            }
            if (array != null) {
                return array;
            }
            Object result = (inflated != null) ? inflated.get() : null;
            if (result == null) {
                result = handedOut(assembleHistory());
                inflated = new WeakReference<>(result);
            }
            return result;
        }

        /** The cells of the history in the form the tile keeps them in. */
        private Object handedOut(Object cells) {
            if (grid && (cells instanceof int[] ints)) {
                return IntGrid.of(ints);
            } else if (grid && (cells instanceof short[] shorts)) {
                return ShortGrid.of(shorts);
            } else if (grid && (cells instanceof byte[] bytes)) {
                return ByteGrid.of(bytes);
            } else {
                return cells;
            }
        }

        /**
         * The current cells for reading only, without keeping a decoded copy of a parked version: its array, its
         * parked plane decoded into a reusable buffer of the current thread (see {@link ParkedPlane#peek()}), or a
         * cached assembly of its history.
         *
         * @return The cells, or {@code null} if they would have to be assembled from the history.
         */
        synchronized Object peek() {
            if (array != null) {
                return array;
            } else if (parked != null) {
                return parked.peek();
            } else {
                return (inflated != null) ? inflated.get() : null;
            }
        }

        /**
         * The cell at {@code x}, {@code y} of this version if it can be read without decoding a parked plane: from its
         * array, or from the edges its parked plane keeps (see {@link ParkedPlane#edgeCell(int, int)}).
         *
         * @return The cell (unsigned for byte and short cells), or {@link Long#MIN_VALUE} if it cannot be read this way.
         */
        synchronized long edgeCell(int x, int y) {
            if (array != null) {
                return cell(array, x | (y << 7));
            } else if (parked != null) {
                return parked.edgeCell(x, y);
            } else {
                return Long.MIN_VALUE;
            }
        }

        synchronized Object edit() {
            discardParked();
            if (array == null) {
                // A history version made editable again (an edit after an undo without a new save point). The undo
                // manager hands out the same object in that case, and readers of this frame see the edits, as before
                array = read();
                owned = true;
                pages = null;
                inflated = null;
                // The base may be shared with other versions; it is released once none of them refers to it
                base = null;
            } else if (! owned) {
                array = Pages.copy(array);
                owned = true;
            }
            return array;
        }

        @Override
        public synchronized GridVersion clone() {
            discardParked();
            final Object source = (array != null) ? array : ((inflated != null) ? inflated.get() : null);
            // A history version nobody is reading is assembled straight into the copy
            final GridVersion copy = new GridVersion((source != null) ? Pages.copy(source) : handedOut(assembleHistory()), true,
                    this, grid);
            if ((array != null) && Pages.pageable(array)) {
                // This version becomes history
                makeHistory((parent != null) ? parent.get() : null);
                inflated = new WeakReference<>(array);
                array = null;
                owned = false;
            }
            return copy;
        }

        /**
         * Store the array as history: pages shared with the previous version where possible, on top of the previous
         * version's base plane if it has one, or as a new base plane when that is smaller than the pages it would add.
         */
        private void makeHistory(GridVersion previous) {
            Object[] previousPages = null;
            ParkedPlane previousBase = null;
            Object previousContent = null;
            if (previous != null) {
                synchronized (previous) {
                    previousPages = previous.pages;
                    previousBase = previous.base;
                    if (previousBase != null) {
                        // Usually still cached, since it was the editable array until the previous save point
                        previousContent = (previous.inflated != null) ? previous.inflated.get() : null;
                        if (previousContent == null) {
                            previousContent = previous.assembleHistory();
                        }
                    }
                }
            }
            // The history is kept in arrays, whatever the tile keeps the editable cells in
            final Object array = Pages.plain(this.array);
            previousContent = Pages.plain(previousContent);
            length = Pages.length(array);
            final Object[] candidate = (previousBase != null)
                    ? Pages.paginateOverPrevious(array, previousPages, previousContent)
                    : Pages.paginate(array, previousPages);
            final int addedBytes = Pages.addedBytes(candidate, previousPages, array);
            final int limit = Math.max(MIN_COMPACT_HISTORY_BYTES, (previousBase != null) ? previousBase.encodedSize() : 0);
            if (addedBytes > limit) {
                final ParkedPlane plane = ParkedPlane.park(array);
                if ((plane != null) && (plane.encodedSize() < addedBytes)) {
                    base = plane;
                    pages = null;
                    return;
                } else if (plane != null) {
                    plane.release();
                }
            }
            base = previousBase;
            pages = candidate;
        }

        /** The content of this history version: its base plane (if any) with its own pages on top. */
        private Object assembleHistory() {
            if (base == null) {
                return Pages.assemble(pages, length);
            }
            final Object content = base.copy();
            if (pages != null) {
                Pages.overlay(content, pages);
            }
            return content;
        }

        /**
         * Park the editable array owned by this version. A history version needs no parking: the tile only holds a
         * cached copy of its pages, which it may simply drop. A shared array is left alone.
         *
         * @return {@code true} if the tile may drop its reference to the array of this version.
         */
        synchronized boolean park() {
            if (array == null) {
                return true;
            } else if (! owned) {
                return false;
            } else if (parked == null) {
                parked = ParkedPlane.park(array);
                if (parked == null) {
                    return false;
                }
            }
            // Either just parked, or an unmodified copy of the parked plane
            array = null;
            return true;
        }

        synchronized boolean hasParkedCopy() {
            return parked != null;
        }

        /** The array is about to be modified (or to become history), so the parked copy is stale from now on. */
        private void discardParked() {
            if (parked != null) {
                if (array == null) {
                    array = parked.restore();
                } else {
                    parked.release();
                }
                parked = null;
            }
        }

        private Object array;
        private ParkedPlane parked;
        /**
         * A compact native plane under the pages of this history version; {@code null} pages then stand for the
         * corresponding part of the base. Shared with the versions that follow it, so it is never released directly.
         */
        private ParkedPlane base;
        private boolean owned;
        private Object[] pages;
        private int length;
        private WeakReference<Object> inflated;
        private final WeakReference<GridVersion> parent;
        private final boolean grid;
    }

    static final class LayerDataVersion implements org.pepsoft.util.undo.Cloneable<LayerDataVersion> {
        LayerDataVersion(Map<Layer, ByteGrid> map, LayerDataVersion parent) {
            this.map = map;
            this.parent = (parent != null) ? new WeakReference<>(parent) : null;
        }

        /**
         * The map of this version for its layers, their order and its class, if that is known without assembling the
         * history, otherwise {@code null}. The values of parked layers are placeholders.
         */
        synchronized Map<Layer, ByteGrid> structure() {
            if (map != null) {
                return map;
            } else if (parkedLayers != null) {
                return parkedLayers.map();
            }
            return (inflated != null) ? inflated.get() : null;
        }

        /** Whether {@link #peek(Layer)} can answer without assembling the history. */
        synchronized boolean canPeek() {
            return (map != null) || (parkedLayers != null) || ((inflated != null) && (inflated.get() != null));
        }

        /**
         * The values of one layer for reading only, without keeping decoded copies of parked layers.
         *
         * @return The values, or {@code null} if the version does not hold the layer.
         */
        synchronized ByteGrid peek(Layer layer) {
            if (map != null) {
                return map.get(layer);
            } else if (parkedLayers != null) {
                return parkedLayers.peek(layer);
            }
            final Map<Layer, ByteGrid> cached = (inflated != null) ? inflated.get() : null;
            return (cached != null) ? cached.get(layer) : read().get(layer);
        }

        synchronized Map<Layer, ByteGrid> read() {
            if ((parkedLayers != null) && (map == null)) {
                map = parkedLayers.restoreCopy();
            }
            if (map != null) {
                return map;
            }
            Map<Layer, ByteGrid> result = (inflated != null) ? inflated.get() : null;
            if (result == null) {
                result = new HashMap<>(cold.size() * 2);
                for (Map.Entry<Layer, Object> entry: cold.entrySet()) {
                    final Object value = entry.getValue();
                    final ByteGrid values;
                    if (value instanceof ByteGrid grid) {
                        values = grid;
                    } else if (value instanceof BasedPages based) {
                        values = ByteGrid.of(based.content());
                    } else {
                        values = ByteGrid.of((byte[]) Pages.assemble((Object[]) value, -1));
                    }
                    result.put(entry.getKey(), values);
                }
                inflated = new WeakReference<>(result);
            }
            return result;
        }

        Map<Layer, ByteGrid> edit() {
            final Map<Layer, ByteGrid> result;
            final List<Map.Entry<Layer, ByteGrid>> released = new ArrayList<>();
            synchronized (this) {
                discardParked();
                if (map == null) {
                    // A history version made editable again; arrays it still has directly may be shared with older
                    // versions, so treat them as borrowed
                    final Map<Layer, ByteGrid> current = read();
                    borrowed = new HashMap<>();
                    for (Map.Entry<Layer, Object> entry: cold.entrySet()) {
                        if (entry.getValue() instanceof ByteGrid values) {
                            borrowed.put(entry.getKey(), values);
                        }
                    }
                    map = current;
                    cold = null;
                    inflated = null;
                } else if (borrowed != null) {
                    // Forget arrays the tile replaced or removed since the last edit, so that they are not retained
                    for (Iterator<Map.Entry<Layer, ByteGrid>> i = borrowed.entrySet().iterator(); i.hasNext(); ) {
                        final Map.Entry<Layer, ByteGrid> entry = i.next();
                        if (map.get(entry.getKey()) != entry.getValue()) {
                            released.add(entry);
                            i.remove();
                        }
                    }
                }
                result = map;
            }
            released.forEach(entry -> retire(entry.getKey(), entry.getValue()));
            return result;
        }

        ByteGrid detach(Layer layer, ByteGrid values, boolean globallyShared) {
            final boolean wasBorrowed;
            final ByteGrid copy;
            synchronized (this) {
                discardParked();
                wasBorrowed = (borrowed != null) && (borrowed.get(layer) == values);
                if (! (wasBorrowed || globallyShared)) {
                    return values;
                }
                if (wasBorrowed) {
                    borrowed.remove(layer);
                }
                copy = values.duplicate();
                map.put(layer, copy);
            }
            if (wasBorrowed && ! globallyShared) {
                retire(layer, values);
            }
            return copy;
        }

        synchronized void layersRemoved(Collection<Layer> layers) {
            discardParked();
            if (map != null) {
                map.keySet().removeAll(layers);
            } else {
                cold.keySet().removeAll(layers);
                final Map<Layer, ByteGrid> current = (inflated != null) ? inflated.get() : null;
                if (current != null) {
                    current.keySet().removeAll(layers);
                }
            }
        }

        @Override
        public synchronized LayerDataVersion clone() {
            discardParked();
            final Map<Layer, ByteGrid> source = read();
            final LayerDataVersion copy = new LayerDataVersion(new HashMap<>(source), this);
            copy.borrowed = new HashMap<>(source);
            if (map != null) {
                // This version becomes history. Its arrays are all shared with the copy for now
                cold = new HashMap<>(map);
                inflated = new WeakReference<>(map);
                map = null;
                borrowed = null;
            }
            return copy;
        }

        /**
         * The editable descendant of this version no longer uses {@code values} for {@code layer}: store it as pages in
         * every history version that still has it directly, sharing pages with the next older version.
         */
        private void retire(Layer layer, ByteGrid values) {
            final List<LayerDataVersion> holders = new ArrayList<>();
            Object older = null;
            for (LayerDataVersion version = (parent != null) ? parent.get() : null; version != null; version = version.parent()) {
                synchronized (version) {
                    if (version.cold == null) {
                        break;
                    }
                    final Object value = version.cold.get(layer);
                    if (value != values) {
                        older = value;
                        break;
                    }
                    holders.add(version);
                }
            }
            if (holders.isEmpty()) {
                return;
            }
            // The history is kept in arrays, whatever the tile keeps the editable values in
            final Object history = history(values.toArray(), older);
            for (LayerDataVersion holder: holders) {
                synchronized (holder) {
                    if ((holder.cold != null) && (holder.cold.get(layer) == values)) {
                        holder.cold.put(layer, history);
                    }
                }
            }
        }

        /**
         * The history form of a retired layer array: pages shared with the next older form ({@code older}) where
         * possible, on top of its base plane if it has one, or a new base plane when that is smaller than the pages it
         * would add.
         */
        private static Object history(byte[] values, Object older) {
            if (older instanceof BasedPages based) {
                final Object[] delta = Pages.paginateOverPrevious(values, based.pages, based.content());
                if (Pages.addedBytes(delta, based.pages, values) <= Math.max(MIN_COMPACT_HISTORY_BYTES, based.base.encodedSize())) {
                    return new BasedPages(based.base, delta);
                }
            }
            final Object[] olderPages = (older instanceof Object[] pages) ? pages : null;
            final Object[] pages = Pages.paginate(values, olderPages);
            final int addedBytes = Pages.addedBytes(pages, olderPages, values);
            if (addedBytes > MIN_COMPACT_HISTORY_BYTES) {
                final ParkedPlane plane = ParkedPlane.park(values);
                if ((plane != null) && (plane.encodedSize() < addedBytes)) {
                    return new BasedPages(plane, null);
                } else if (plane != null) {
                    plane.release();
                }
            }
            return pages;
        }

        private LayerDataVersion parent() {
            return (parent != null) ? parent.get() : null;
        }

        /**
         * Park the arrays of the editable map that are not borrowed from history and not globally shared. A history
         * version needs no parking: the tile only holds a cached copy of its map, which it may simply drop.
         *
         * @return {@code true} if the tile may drop its reference to the map of this version.
         */
        synchronized boolean park() {
            if (map == null) {
                return true;
            } else if (parkedLayers != null) {
                // An unmodified copy of the parked layers
                parkedLayers.repark();
                map = null;
                return true;
            }
            final Map<Layer, ByteGrid> shared = borrowed;
            final ParkedLayerMap parked = ParkedLayerMap.park(map, values -> Tile.isSharedLayerDataBuffer(values)
                    || ((shared != null) && shared.containsValue(values)));
            if (parked == null) {
                return false;
            }
            parkedLayers = parked;
            map = null;
            return true;
        }

        synchronized boolean hasParkedCopy() {
            return parkedLayers != null;
        }

        /**
         * The map is about to be modified (or to become history), so the parked copies are stale from now on. Borrowed
         * and shared arrays keep their identity.
         */
        private void discardParked() {
            if (parkedLayers != null) {
                if (map == null) {
                    map = parkedLayers.restore();
                } else {
                    parkedLayers.release();
                }
                parkedLayers = null;
            }
        }

        private Map<Layer, ByteGrid> map;
        private ParkedLayerMap parkedLayers;
        private Map<Layer, ByteGrid> borrowed;
        private Map<Layer, Object> cold;
        private WeakReference<Map<Layer, ByteGrid>> inflated;
        private final WeakReference<LayerDataVersion> parent;
    }

    /**
     * A version of the bit layer map of a tile. The editable version holds the tile's live map. A history version, and
     * the editable version while its tile is idle, keep their per block bit layers in compact native storage instead
     * (see {@link ParkedBitLayers#parkDetached(Map)}), and reading them decodes a new map, which is cached weakly. Maps
     * handed out are never changed in place by parking, so snapshots may go on reading them.
     */
    static final class BitLayerDataVersion implements org.pepsoft.util.undo.Cloneable<BitLayerDataVersion> {
        BitLayerDataVersion(Map<Layer, BitGrid> map) {
            this.map = map;
        }

        /** The map of this version for its layers; the values of parked layers are placeholders. */
        synchronized Map<Layer, BitGrid> structure() {
            if (map != null) {
                return map;
            }
            final Map<Layer, BitGrid> cached = (inflated != null) ? inflated.get() : null;
            return (cached != null) ? cached : parked.map();
        }

        /**
         * The values of one layer for reading only, without keeping decoded copies of parked layers.
         *
         * @return The values, or {@code null} if the version does not hold the layer.
         */
        synchronized BitGrid peek(Layer layer) {
            if (map != null) {
                return map.get(layer);
            }
            final Map<Layer, BitGrid> cached = (inflated != null) ? inflated.get() : null;
            return (cached != null) ? cached.get(layer) : parked.peek(layer);
        }

        synchronized Map<Layer, BitGrid> read() {
            if (map != null) {
                return map;
            }
            Map<Layer, BitGrid> result = (inflated != null) ? inflated.get() : null;
            if (result == null) {
                result = parked.restoreDetached();
                inflated = new WeakReference<>(result);
            }
            return result;
        }

        synchronized Map<Layer, BitGrid> edit() {
            if (map == null) {
                // The editable version after its tile was idle, or a history version made editable again (an edit
                // after an undo without a new save point), whose readers see the edits, as before
                map = read();
                inflated = null;
            }
            if (parked != null) {
                parked.release();
                parked = null;
            }
            return map;
        }

        @Override
        public synchronized BitLayerDataVersion clone() {
            final Map<Layer, BitGrid> content = read();
            final BitLayerDataVersion copy = new BitLayerDataVersion(ObjectUtils.copyObject(content));
            // This version becomes history
            if (parked == null) {
                parked = ParkedBitLayers.parkDetached(content);
            }
            if (parked != null) {
                map = null;
                inflated = new WeakReference<>(content);
            }
            return copy;
        }

        /**
         * Park the per block bit layers of the editable map. A version without a live map needs no parking: the tile
         * only holds a decoded copy of its bit layers, which it may simply drop.
         *
         * @return {@code true} if the tile may drop its reference to the map of this version.
         */
        synchronized boolean park() {
            if (map == null) {
                return true;
            }
            parked = ParkedBitLayers.parkDetached(map);
            if (parked == null) {
                return false;
            }
            map = null;
            return true;
        }

        synchronized boolean hasParkedCopy() {
            return parked != null;
        }

        /** The live map of the editable version; {@code null} while the version is parked or is history. */
        private Map<Layer, BitGrid> map;
        /** The per block bit layers in native storage, kept for as long as they are unmodified. */
        private ParkedBitLayers parked;
        private WeakReference<Map<Layer, BitGrid>> inflated;
    }

    /**
     * The history form of one layer array: a compact native base plane, shared with the later forms derived from it,
     * with the pages that differ from it on top ({@code null} pages stand for the base).
     */
    private static final class BasedPages {
        BasedPages(ParkedPlane base, Object[] pages) {
            this.base = base;
            this.pages = pages;
        }

        byte[] content() {
            final byte[] content = (byte[]) base.copy();
            if (pages != null) {
                Pages.overlay(content, pages);
            }
            return content;
        }

        final ParkedPlane base;
        final Object[] pages;
    }

    /**
     * Immutable 16x16 pages of a 128x128 grid stored in a byte[], short[] or int[] in row-major order, with one element
     * per cell or (for byte[]s of half the size) two nibbles per byte. A page is an array of the same type holding 16
     * rows of the page, and may be shared between versions.
     */
    static final class Pages {
        private Pages() {
            // Utility class
        }

        /** Whether the array is a full grid (one element per cell) or a nibble grid (two cells per byte). */
        static boolean pageable(Object array) {
            final int length = length(array);
            return (length == ROWS * ROWS) || ((length == ROWS * ROWS / 2) && (array instanceof byte[]));
        }

        static Object[] paginate(Object array, Object[] previous) {
            final int length = length(array);
            final int rowLength = length / ROWS, pageRowLength = rowLength / PAGES_PER_ROW, pageLength = pageRowLength * PAGE_ROWS;
            final Object[] pages = new Object[PAGES_PER_ROW * PAGES_PER_ROW];
            final boolean comparable = (previous != null) && (previous.length == pages.length) && (previous[0] != null)
                    && (previous[0].getClass() == array.getClass()) && (length(previous[0]) == pageLength);
            Map<Long, Object> uniformPages = null;
            for (int page = 0; page < pages.length; page++) {
                final int start = (page / PAGES_PER_ROW) * PAGE_ROWS * rowLength + (page % PAGES_PER_ROW) * pageRowLength;
                if (comparable && equalRows(array, start, rowLength, previous[page], pageRowLength)) {
                    pages[page] = previous[page];
                    continue;
                }
                final long uniformValue = uniformValue(array, start, rowLength, pageRowLength);
                if (uniformValue != NOT_UNIFORM) {
                    if (uniformPages == null) {
                        uniformPages = new HashMap<>();
                    }
                    Object uniformPage = uniformPages.get(uniformValue);
                    if (uniformPage == null) {
                        uniformPage = extract(array, start, rowLength, pageRowLength, pageLength);
                        uniformPages.put(uniformValue, uniformPage);
                    }
                    pages[page] = uniformPage;
                } else {
                    pages[page] = extract(array, start, rowLength, pageRowLength, pageLength);
                }
            }
            return pages;
        }

        static Object assemble(Object[] pages, int length) {
            final int pageLength = length(pages[0]);
            if (length < 0) {
                length = pageLength * pages.length;
            }
            final int rowLength = length / ROWS, pageRowLength = rowLength / PAGES_PER_ROW;
            final Object array = newArray(pages[0], length);
            for (int page = 0; page < pages.length; page++) {
                final int start = (page / PAGES_PER_ROW) * PAGE_ROWS * rowLength + (page % PAGES_PER_ROW) * pageRowLength;
                for (int row = 0; row < PAGE_ROWS; row++) {
                    System.arraycopy(pages[page], row * pageRowLength, array, start + row * rowLength, pageRowLength);
                }
            }
            return array;
        }

        /** The cells of a grid buffer as an array: the array itself, or a copy of the cells of a {@link NativeGrid}. */
        static Object plain(Object cells) {
            if (cells instanceof IntGrid grid) {
                return grid.toArray();
            } else if (cells instanceof ShortGrid grid) {
                return grid.toArray();
            } else if (cells instanceof ByteGrid grid) {
                return grid.toArray();
            } else {
                return cells;
            }
        }

        static Object copy(Object array) {
            if (array instanceof IntGrid grid) {
                return grid.duplicate();
            } else if (array instanceof ShortGrid grid) {
                return grid.duplicate();
            } else if (array instanceof ByteGrid grid) {
                return grid.duplicate();
            } else if (array instanceof short[] values) {
                return values.clone();
            } else if (array instanceof byte[] values) {
                return values.clone();
            } else if (array instanceof int[] values) {
                return values.clone();
            } else {
                throw new IllegalArgumentException("Unsupported grid type " + array.getClass());
            }
        }

        /**
         * The size in bytes of the distinct pages in {@code pages} that are not taken from {@code previous}, i.e. what
         * the pages of a new history version add to the history.
         */
        static int addedBytes(Object[] pages, Object[] previous, Object array) {
            final Set<Object> known = Collections.newSetFromMap(new IdentityHashMap<>());
            if (previous != null) {
                known.addAll(Arrays.asList(previous));
            }
            final Set<Object> added = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object page: pages) {
                if ((page != null) && (! known.contains(page))) {
                    added.add(page);
                }
            }
            return added.size() * (byteSize(array) / pages.length);
        }

        /**
         * Pages of {@code array} on top of the base of the previous version: where a page is unchanged from the
         * previous version ({@code previousContent}) its page of that version is taken over, which is {@code null}
         * where that version uses the base; changed pages are new.
         */
        static Object[] paginateOverPrevious(Object array, Object[] previousPages, Object previousContent) {
            final int length = length(array);
            final int rowLength = length / ROWS, pageRowLength = rowLength / PAGES_PER_ROW, pageLength = pageRowLength * PAGE_ROWS;
            final Object[] pages = new Object[PAGES_PER_ROW * PAGES_PER_ROW];
            for (int page = 0; page < pages.length; page++) {
                final int start = (page / PAGES_PER_ROW) * PAGE_ROWS * rowLength + (page % PAGES_PER_ROW) * pageRowLength;
                if (equalRegions(array, previousContent, start, rowLength, pageRowLength)) {
                    pages[page] = (previousPages != null) ? previousPages[page] : null;
                } else {
                    pages[page] = extract(array, start, rowLength, pageRowLength, pageLength);
                }
            }
            return pages;
        }

        /** Copy the non-null pages over the corresponding parts of {@code array}. */
        static void overlay(Object array, Object[] pages) {
            final int rowLength = length(array) / ROWS, pageRowLength = rowLength / PAGES_PER_ROW;
            for (int page = 0; page < pages.length; page++) {
                if (pages[page] == null) {
                    continue;
                }
                final int start = (page / PAGES_PER_ROW) * PAGE_ROWS * rowLength + (page % PAGES_PER_ROW) * pageRowLength;
                for (int row = 0; row < PAGE_ROWS; row++) {
                    System.arraycopy(pages[page], row * pageRowLength, array, start + row * rowLength, pageRowLength);
                }
            }
        }

        static int byteSize(Object array) {
            if (array instanceof IntGrid) {
                return IntGrid.CELLS * 4;
            } else if (array instanceof ShortGrid) {
                return ShortGrid.CELLS * 2;
            } else if (array instanceof ByteGrid grid) {
                return grid.length();
            } else if (array instanceof short[] values) {
                return values.length * 2;
            } else if (array instanceof int[] values) {
                return values.length * 4;
            } else {
                return length(array);
            }
        }

        static int length(Object array) {
            if (array instanceof ByteGrid grid) {
                return grid.length();
            } else if (array instanceof NativeGrid) {
                return NativeGrid.CELLS;
            } else if (array instanceof short[] values) {
                return values.length;
            } else if (array instanceof byte[] values) {
                return values.length;
            } else if (array instanceof int[] values) {
                return values.length;
            } else {
                throw new IllegalArgumentException("Unsupported grid type " + array.getClass());
            }
        }

        private static Object newArray(Object type, int length) {
            if (type instanceof short[]) {
                return new short[length];
            } else if (type instanceof byte[]) {
                return new byte[length];
            } else {
                return new int[length];
            }
        }

        private static Object extract(Object array, int start, int rowLength, int pageRowLength, int pageLength) {
            final Object page = newArray(array, pageLength);
            for (int row = 0; row < PAGE_ROWS; row++) {
                System.arraycopy(array, start + row * rowLength, page, row * pageRowLength, pageRowLength);
            }
            return page;
        }

        /** Whether the page starting at {@code start} is the same in two grids of the same type and size. */
        private static boolean equalRegions(Object array, Object other, int start, int rowLength, int pageRowLength) {
            if (array instanceof short[] values) {
                final short[] otherValues = (short[]) other;
                for (int row = 0; row < PAGE_ROWS; row++) {
                    for (int index = start + row * rowLength, end = index + pageRowLength; index < end; index++) {
                        if (values[index] != otherValues[index]) {
                            return false;
                        }
                    }
                }
            } else if (array instanceof byte[] values) {
                final byte[] otherValues = (byte[]) other;
                for (int row = 0; row < PAGE_ROWS; row++) {
                    for (int index = start + row * rowLength, end = index + pageRowLength; index < end; index++) {
                        if (values[index] != otherValues[index]) {
                            return false;
                        }
                    }
                }
            } else {
                final int[] values = (int[]) array, otherValues = (int[]) other;
                for (int row = 0; row < PAGE_ROWS; row++) {
                    for (int index = start + row * rowLength, end = index + pageRowLength; index < end; index++) {
                        if (values[index] != otherValues[index]) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        // Plain loops: page rows are only 8 to 16 elements long, too short for Arrays.equals() to pay off
        private static boolean equalRows(Object array, int start, int rowLength, Object page, int pageRowLength) {
            if (array instanceof short[] values) {
                final short[] pageValues = (short[]) page;
                for (int row = 0, index = 0; row < PAGE_ROWS; row++) {
                    for (int from = start + row * rowLength, end = from + pageRowLength; from < end; from++, index++) {
                        if (values[from] != pageValues[index]) {
                            return false;
                        }
                    }
                }
            } else if (array instanceof byte[] values) {
                final byte[] pageValues = (byte[]) page;
                for (int row = 0, index = 0; row < PAGE_ROWS; row++) {
                    for (int from = start + row * rowLength, end = from + pageRowLength; from < end; from++, index++) {
                        if (values[from] != pageValues[index]) {
                            return false;
                        }
                    }
                }
            } else {
                final int[] values = (int[]) array, pageValues = (int[]) page;
                for (int row = 0, index = 0; row < PAGE_ROWS; row++) {
                    for (int from = start + row * rowLength, end = from + pageRowLength; from < end; from++, index++) {
                        if (values[from] != pageValues[index]) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        private static long uniformValue(Object array, int start, int rowLength, int pageRowLength) {
            if (array instanceof short[] values) {
                final short value = values[start];
                for (int row = 0; row < PAGE_ROWS; row++) {
                    for (int index = start + row * rowLength, end = index + pageRowLength; index < end; index++) {
                        if (values[index] != value) {
                            return NOT_UNIFORM;
                        }
                    }
                }
                return value;
            } else if (array instanceof byte[] values) {
                final byte value = values[start];
                for (int row = 0; row < PAGE_ROWS; row++) {
                    for (int index = start + row * rowLength, end = index + pageRowLength; index < end; index++) {
                        if (values[index] != value) {
                            return NOT_UNIFORM;
                        }
                    }
                }
                return value;
            } else {
                final int[] values = (int[]) array;
                final int value = values[start];
                for (int row = 0; row < PAGE_ROWS; row++) {
                    for (int index = start + row * rowLength, end = index + pageRowLength; index < end; index++) {
                        if (values[index] != value) {
                            return NOT_UNIFORM;
                        }
                    }
                }
                return value;
            }
        }

        private static final int ROWS = 128, PAGE_ROWS = 16, PAGES_PER_ROW = ROWS / PAGE_ROWS;
        private static final long NOT_UNIFORM = Long.MIN_VALUE;
    }
}
