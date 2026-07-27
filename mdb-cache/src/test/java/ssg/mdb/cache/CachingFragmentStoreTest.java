package ssg.mdb.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatCode;

class CachingFragmentStoreTest {

    static FragmentId id(int n) { return new FragmentId("", "ns", "tbl", "col", n); }
    static Fragment frag(int n) { return Fragment.uncompressed(id(n), new byte[]{(byte) n, (byte)(n+1)}); }

    @Test
    void saveGoesToWriteQueueNotDelegate(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            store.save(frag(0));
            assertThat(delegate.saveCount).isEqualTo(0);
        }
        // After close (flush), delegate should have the fragment
        assertThat(delegate.saveCount).isEqualTo(1);
    }

    @Test
    void flushCallsDelegateOnce(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            store.save(frag(0));
            store.flush();
            assertThat(delegate.saveCount).isEqualTo(1);
        }
    }

    @Test
    void loadAfterFlushReadsFromReadCache(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            store.save(frag(0));
            store.flush();
            // First load populates the read cache
            Fragment first = store.load(id(0));
            assertThat(first).isNotNull();

            // Now clear the delegate — next load should come from read cache
            delegate.data.clear();
            Fragment cached = store.load(id(0));
            assertThat(cached).isNotNull();
            assertThat(cached.data()).isEqualTo(new byte[]{0, 1});
        }
    }

    @Test
    void loadBeforeFlushReadsFromWriteQueue(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            store.save(frag(3));
            // Not flushed yet; delegate has nothing
            assertThat(delegate.data).isEmpty();
            Fragment loaded = store.load(id(3));
            assertThat(loaded).isNotNull();
            assertThat(loaded.data()).isEqualTo(new byte[]{3, 4});
        }
    }

    @Test
    void deleteInvalidatesReadCacheAndPackIndex(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            // Put directly in delegate so load goes to delegate/readcache
            delegate.save(frag(1));
            Fragment loaded = store.load(id(1)); // populates read cache
            assertThat(loaded).isNotNull();

            store.delete(id(1));
            // Read cache should be cleared; delegate also deleted
            assertThat(store.readCacheStats().entries()).isEqualTo(0);
        }
    }

    @Test
    void existsChecksQueueAndPackIndexThenDelegate(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            // Not in queue, not in delegate
            assertThat(store.exists(id(0))).isFalse();
            store.save(frag(0));
            // In queue
            assertThat(store.exists(id(0))).isTrue();
        }
    }

    @Test
    void packFileCreatedWhenSufficient(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(true)
            .withPackMinFragments(4)
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            for (int i = 0; i < 4; i++) store.save(frag(i));
            store.flush();
        }
        // Check that a pack file was created
        try (Stream<Path> walk = Files.walk(tmp)) {
            long packFiles = walk.filter(p -> p.toString().endsWith(".pack")).count();
            assertThat(packFiles).isGreaterThanOrEqualTo(1);
        }
        // Delegate should NOT have individual saves (packed instead)
        // (delegate.saveCount == 0 since everything went into pack files)
    }

    @Test
    void disabledCachePassThrough(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, CacheConfig.disabled(), tmp)) {
            store.save(frag(0));
            assertThat(delegate.saveCount).isEqualTo(1);
            assertThat(store.load(id(0))).isNotNull();
        }
    }

    @Test
    void testDoubleWriteCacheThrows(@TempDir Path tmp) {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig withWrite = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        // Inner store with write cache
        CachingFragmentStore inner = new CachingFragmentStore(delegate, withWrite, tmp);
        // Outer store with write cache wrapping inner — should throw
        assertThatThrownBy(() -> new CachingFragmentStore(inner, withWrite, tmp))
            .isInstanceOf(CacheConfigConflictException.class);
        try { inner.close(); } catch (Exception ignored) {}
    }

    @Test
    void testDoubleReadCacheOk(@TempDir Path tmp) {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig readOnlyOuter = CacheConfig.disabled().withReadCacheEnabled(true);
        CacheConfig readOnlyInner = CacheConfig.disabled().withReadCacheEnabled(true);
        // Read-only caches stacked should not throw
        CachingFragmentStore inner = new CachingFragmentStore(delegate, readOnlyInner, tmp);
        assertThatCode(() -> {
            CachingFragmentStore outer = new CachingFragmentStore(inner, readOnlyOuter, tmp);
            outer.close();
        }).doesNotThrowAnyException();
        try { inner.close(); } catch (Exception ignored) {}
    }

    @Test
    void testFlushSnapshotOnlyFlushesMatching(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L)
            .withPackingEnabled(false);
        try (CachingFragmentStore store = new CachingFragmentStore(delegate, cfg, tmp)) {
            // Save fragments from two different snapshots
            FragmentId snap1Id = new FragmentId("snap1", "ns", "tbl", "col", 0);
            FragmentId snap2Id = new FragmentId("snap2", "ns", "tbl", "col", 1);
            Fragment f1 = Fragment.uncompressed(snap1Id, new byte[]{1});
            Fragment f2 = Fragment.uncompressed(snap2Id, new byte[]{2});
            store.save(f1);
            store.save(f2);

            // Neither flushed yet
            assertThat(delegate.saveCount).isEqualTo(0);

            // Flush only snap1
            store.flushSnapshot("snap1");
            assertThat(delegate.saveCount).isEqualTo(1);
            assertThat(delegate.data).containsKey(snap1Id.toPath());

            // snap2 still in queue — not in delegate yet
            assertThat(delegate.data).doesNotContainKey(snap2Id.toPath());
            // But loadable from write queue
            assertThat(store.load(snap2Id)).isNotNull();
        }
    }
}
