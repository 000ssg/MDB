package ssg.mdb.cache;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * LRU fragment read cache with byte-size cap and TTL eviction.
 *
 * <p>Thread-safe via synchronization on {@code this}.
 */
public final class FragmentReadCache {

    /**
     * Clock seam for deterministic TTL tests (unify_0_2_0 Phase 3 pin tests).
     * A {@code Thread.sleep} stimulus is only a LOWER bound on elapsed time and
     * flips the expiry branch under CI load; pin tests inject the clock instead.
     * Tests must call {@link #restoreClockForTesting()} after use.
     */
    static volatile LongSupplier clock = System::currentTimeMillis;

    static void setClockForTesting(LongSupplier c) { clock = c; }

    static void restoreClockForTesting() { clock = System::currentTimeMillis; }

    private static final class CacheEntry {
        final byte[] data;
        final long expireAt;
        CacheEntry(byte[] data, long expireAt) { this.data = data; this.expireAt = expireAt; }
    }

    private final int maxEntries;
    private final long maxBytes;
    private final long ttlMs;

    private final LinkedHashMap<String, CacheEntry> map;
    private long totalBytes = 0;
    private long hits = 0;
    private long misses = 0;
    private long evictions = 0;

    public FragmentReadCache(CacheConfig config) {
        this.maxEntries = config.readCacheMaxEntries();
        this.maxBytes = config.readCacheMaxBytes();
        this.ttlMs = config.readCacheTtlMs();
        this.map = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return false; // Manual eviction
            }
        };
    }

    public synchronized void put(String path, byte[] data) {
        // Remove existing entry first (to update size correctly)
        CacheEntry existing = map.remove(path);
        if (existing != null) totalBytes -= existing.data.length;

        long expireAt = clock.getAsLong() + ttlMs;
        map.put(path, new CacheEntry(data, expireAt));
        totalBytes += data.length;

        // Evict by size or count
        evictIfNeeded();
    }

    public synchronized byte[] get(String path) {
        CacheEntry entry = map.get(path);
        if (entry == null) { misses++; return null; }
        if (clock.getAsLong() > entry.expireAt) {
            map.remove(path);
            totalBytes -= entry.data.length;
            evictions++;
            misses++;
            return null;
        }
        hits++;
        return entry.data;
    }

    public synchronized void invalidate(String path) {
        CacheEntry e = map.remove(path);
        if (e != null) totalBytes -= e.data.length;
    }

    public synchronized void invalidateAll() {
        map.clear();
        totalBytes = 0;
    }

    public synchronized CacheStats stats() {
        return new CacheStats(hits, misses, evictions, totalBytes, map.size());
    }

    private void evictIfNeeded() {
        // Evict oldest (LRU) entries until within limits
        var it = map.entrySet().iterator();
        while (it.hasNext() && (map.size() > maxEntries || totalBytes > maxBytes)) {
            var entry = it.next();
            totalBytes -= entry.getValue().data.length;
            it.remove();
            evictions++;
        }
    }
}
