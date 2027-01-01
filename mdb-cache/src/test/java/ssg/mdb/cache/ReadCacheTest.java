package ssg.mdb.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class ReadCacheTest {

    private static CacheConfig cfg() {
        return CacheConfig.defaults()
            .withReadCacheMaxEntries(5)
            .withReadCacheMaxBytes(1000L)
            .withReadCacheTtlMs(500L);
    }

    @AfterEach
    void restoreClasspathState() {
        FragmentReadCache.restoreClockForTesting();
    }

    /**
     * Pin test (unify_0_2_0 Phase 3): the TTL expiry branch is exercised with an
     * injected clock, deterministically, 1 ms on each side of the deadline.
     * The sleep-based {@code ttlEviction} remains as a real-time sanity check.
     */
    @Test
    void ttlNotExpiredAtDeadlineMinusOneMs() {
        final long[] now = {1_000_000L};
        FragmentReadCache.setClockForTesting(() -> now[0]);
        FragmentReadCache cache = new FragmentReadCache(
            CacheConfig.defaults().withReadCacheTtlMs(100L));
        cache.put("a", new byte[]{1}); // expireAt = 1_000_100
        now[0] = 1_000_099L;
        assertThat(cache.get("a")).isEqualTo(new byte[]{1});
    }

    @Test
    void ttlExpiredAtDeadlinePlusOneMs() {
        final long[] now = {1_000_000L};
        FragmentReadCache.setClockForTesting(() -> now[0]);
        FragmentReadCache cache = new FragmentReadCache(
            CacheConfig.defaults().withReadCacheTtlMs(100L));
        cache.put("a", new byte[]{1}); // expireAt = 1_000_100
        now[0] = 1_000_101L;
        assertThat(cache.get("a")).isNull();
    }

    @Test
    void putAndGet() {
        FragmentReadCache cache = new FragmentReadCache(cfg());
        byte[] data = new byte[]{1, 2, 3};
        cache.put("ns/tbl/col/0.frag", data);
        assertThat(cache.get("ns/tbl/col/0.frag")).isEqualTo(data);
    }

    @Test
    void missReturnsNull() {
        FragmentReadCache cache = new FragmentReadCache(cfg());
        assertThat(cache.get("ns/tbl/col/99.frag")).isNull();
    }

    @Test
    void ttlEviction() throws InterruptedException {
        FragmentReadCache cache = new FragmentReadCache(
            CacheConfig.defaults().withReadCacheTtlMs(50L));
        cache.put("a", new byte[]{1});
        Thread.sleep(100);
        assertThat(cache.get("a")).isNull();
    }

    @Test
    void lruEviction() {
        FragmentReadCache cache = new FragmentReadCache(
            CacheConfig.defaults().withReadCacheMaxEntries(3).withReadCacheMaxBytes(Long.MAX_VALUE));
        cache.put("a", new byte[10]);
        cache.put("b", new byte[10]);
        cache.put("c", new byte[10]);
        // Access "a" to make it recently used
        cache.get("a");
        // Add "d" — should evict "b" (least recently used)
        cache.put("d", new byte[10]);
        // "b" should be evicted; "a", "c", "d" present
        assertThat(cache.get("b")).isNull();
        assertThat(cache.get("a")).isNotNull();
        assertThat(cache.get("d")).isNotNull();
    }

    @Test
    void byteSizeEviction() {
        FragmentReadCache cache = new FragmentReadCache(
            CacheConfig.defaults().withReadCacheMaxEntries(100).withReadCacheMaxBytes(30L));
        cache.put("a", new byte[10]);
        cache.put("b", new byte[10]);
        cache.put("c", new byte[10]);
        // Adding d should evict the oldest
        cache.put("d", new byte[10]);
        CacheStats stats = cache.stats();
        assertThat(stats.totalBytes()).isLessThanOrEqualTo(30L);
    }

    @Test
    void invalidate() {
        FragmentReadCache cache = new FragmentReadCache(cfg());
        cache.put("a", new byte[]{5});
        cache.invalidate("a");
        assertThat(cache.get("a")).isNull();
    }

    @Test
    void invalidateAll() {
        FragmentReadCache cache = new FragmentReadCache(cfg());
        cache.put("a", new byte[]{1});
        cache.put("b", new byte[]{2});
        cache.invalidateAll();
        assertThat(cache.get("a")).isNull();
        assertThat(cache.get("b")).isNull();
        assertThat(cache.stats().totalBytes()).isEqualTo(0);
    }

    @Test
    void statsTracking() {
        FragmentReadCache cache = new FragmentReadCache(cfg());
        cache.put("a", new byte[]{1});
        cache.get("a"); // hit
        cache.get("b"); // miss
        CacheStats stats = cache.stats();
        assertThat(stats.hits()).isEqualTo(1);
        assertThat(stats.misses()).isEqualTo(1);
    }
}
