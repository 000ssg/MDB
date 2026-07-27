package ssg.mdb.cache;

/**
 * Thrown when two {@link CachingFragmentStore} layers are stacked and both have
 * write-caching enabled, which causes double-buffering and cross-client stale reads.
 *
 * <p>Use {@code CacheConfig.disabled()} or {@code config.withWriteCacheEnabled(false)} on
 * the inner store when nesting caching layers.
 */
public class CacheConfigConflictException extends IllegalArgumentException {
    public CacheConfigConflictException(String msg) { super(msg); }
}
