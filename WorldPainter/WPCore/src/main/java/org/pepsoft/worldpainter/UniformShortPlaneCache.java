package org.pepsoft.worldpainter;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Bounded weak interning of uniform two byte grids. Accepted grids are immutable until detached by their owner. */
final class UniformShortPlaneCache {
    UniformShortPlaneCache(ShortGrid zero, int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Invalid plane cache bounds");
        this.zero = zero;
        this.capacity = capacity;
        shared.add(zero);
    }

    ShortGrid uniform(short value) { return intern(value, null); }

    ShortGrid intern(ShortGrid values) {
        if (values == null || isShared(values)) return values;
        short value = values.get(0);
        return values.isUniform(value) ? intern(value, values) : values;
    }

    boolean isShared(ShortGrid values) { return values != null && shared.contains(values); }

    private synchronized ShortGrid intern(short value, ShortGrid candidate) {
        if (value == 0) return zero;
        int key = value & 0xffff;
        WeakReference<ShortGrid> reference = cache.get(key);
        ShortGrid values = reference == null ? null : reference.get();
        if (values == null) {
            values = candidate == null ? ShortGrid.filled(value) : candidate;
            shared.add(values);
            cache.put(key, new WeakReference<>(values));
            if (cache.size() > capacity) cache.remove(cache.keySet().iterator().next());
        }
        return values;
    }

    private final ShortGrid zero;
    private final int capacity;
    private final Map<Integer, WeakReference<ShortGrid>> cache = new LinkedHashMap<>(16, .75f, true);
    // Eviction must not make an array still held by live tiles writable. This registry retains no plane strongly.
    private final Set<ShortGrid> shared = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
}
