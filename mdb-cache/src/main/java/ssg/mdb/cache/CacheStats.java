package ssg.mdb.cache;

/** Snapshot of read-cache statistics. */
public record CacheStats(long hits, long misses, long evictions, long totalBytes, int entries) {
    public static final CacheStats EMPTY = new CacheStats(0, 0, 0, 0, 0);
}
