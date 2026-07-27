package ssg.mdb.cache;

/**
 * Configuration for the fragment caching layer.
 *
 * <p>All parameters have reasonable defaults suitable for a development workstation.
 * Production tuning guide is in doc/CACHING.md.
 */
public record CacheConfig(
    // ── Write / flush queue ──────────────────────────────────────────────────
    boolean writeCacheEnabled,
    int     flushQueueMaxFragments,
    long    flushQueueTimeoutMs,
    boolean storeCompressedInWriteCache,

    // ── Pack-file grouping ────────────────────────────────────────────────────
    boolean packingEnabled,
    int     packMinFragments,
    long    packMaxSizeBytes,

    // ── Read cache ────────────────────────────────────────────────────────────
    boolean readCacheEnabled,
    int     readCacheMaxEntries,
    long    readCacheMaxBytes,
    long    readCacheTtlMs
) {
    public static final int  DEFAULT_FLUSH_QUEUE_MAX        = 64;
    public static final long DEFAULT_FLUSH_TIMEOUT_MS       = 500L;
    public static final int  DEFAULT_PACK_MIN_FRAGMENTS     = 4;
    public static final long DEFAULT_PACK_MAX_BYTES         = 32L * 1024 * 1024;
    public static final int  DEFAULT_READ_CACHE_MAX_ENTRIES = 10_000;
    public static final long DEFAULT_READ_CACHE_MAX_BYTES   = 128L * 1024 * 1024;
    public static final long DEFAULT_READ_CACHE_TTL_MS      = 60_000L;

    /** Default configuration — all caches enabled, sensible limits. */
    public static CacheConfig defaults() {
        return new CacheConfig(
            true, DEFAULT_FLUSH_QUEUE_MAX, DEFAULT_FLUSH_TIMEOUT_MS, false,
            true, DEFAULT_PACK_MIN_FRAGMENTS, DEFAULT_PACK_MAX_BYTES,
            true, DEFAULT_READ_CACHE_MAX_ENTRIES, DEFAULT_READ_CACHE_MAX_BYTES,
            DEFAULT_READ_CACHE_TTL_MS
        );
    }

    /** Caching completely disabled — useful for testing baseline performance. */
    public static CacheConfig disabled() {
        return new CacheConfig(
            false, DEFAULT_FLUSH_QUEUE_MAX, DEFAULT_FLUSH_TIMEOUT_MS, false,
            false, DEFAULT_PACK_MIN_FRAGMENTS, DEFAULT_PACK_MAX_BYTES,
            false, DEFAULT_READ_CACHE_MAX_ENTRIES, DEFAULT_READ_CACHE_MAX_BYTES,
            DEFAULT_READ_CACHE_TTL_MS
        );
    }

    public CacheConfig withWriteCacheEnabled(boolean v) {
        return new CacheConfig(v, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withFlushQueueMaxFragments(int v) {
        return new CacheConfig(writeCacheEnabled, v, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withFlushQueueTimeoutMs(long v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, v, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withPackingEnabled(boolean v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            v, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withPackMinFragments(int v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, v, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withReadCacheEnabled(boolean v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            v, readCacheMaxEntries, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withReadCacheMaxEntries(int v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, v, readCacheMaxBytes, readCacheTtlMs);
    }

    public CacheConfig withReadCacheMaxBytes(long v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, v, readCacheTtlMs);
    }

    public CacheConfig withReadCacheTtlMs(long v) {
        return new CacheConfig(writeCacheEnabled, flushQueueMaxFragments, flushQueueTimeoutMs, storeCompressedInWriteCache,
            packingEnabled, packMinFragments, packMaxSizeBytes,
            readCacheEnabled, readCacheMaxEntries, readCacheMaxBytes, v);
    }
}
