package org.jnode.fs.ntfs.dedup;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Keeps the values that were used last, up to a total size. The last value is kept whatever its size.
 */
final class DedupCache<K, V> {

    /**
     * What an entry takes besides its value, rounded up: its key and the objects around both. It counts, as the values of a
     * volume with many small files are smaller than that.
     */
    static final int ENTRY_OVERHEAD = 512;

    private final long maxSize;
    private final Map<K, Entry<V>> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long size;

    DedupCache(long maxSize) {
        this.maxSize = maxSize;
    }

    /**
     * Gets a value, or {@code null} if it is not here.
     */
    synchronized V get(K key) {
        Entry<V> entry = entries.get(key);
        return entry == null ? null : entry.value;
    }

    synchronized void put(K key, V value, int valueSize) {
        int entrySize = valueSize + ENTRY_OVERHEAD;
        Entry<V> replaced = entries.put(key, new Entry<>(value, entrySize));
        size += entrySize - (replaced == null ? 0 : replaced.size);
        for (Iterator<Entry<V>> oldest = entries.values().iterator(); size > maxSize && entries.size() > 1; ) {
            size -= oldest.next().size;
            oldest.remove();
        }
    }

    private static final class Entry<V> {
        private final V value;
        private final int size;

        Entry(V value, int size) {
            this.value = value;
            this.size = size;
        }
    }
}
