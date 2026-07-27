package ssg.mdb.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;

class WriteQueueTest {

    static FragmentId id(int n) {
        return new FragmentId("", "ns", "tbl", "col", n);
    }

    static Fragment frag(int n) {
        return Fragment.uncompressed(id(n), new byte[]{(byte) n});
    }

    @Test
    void enqueueAndFlushBySize(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(false)
            .withFlushQueueMaxFragments(3)
            .withFlushQueueTimeoutMs(60_000L);
        PackIndex packIndex = new PackIndex();
        try (FragmentWriteCache wc = new FragmentWriteCache(delegate, cfg, tmp, packIndex)) {
            wc.enqueue(frag(0));
            wc.enqueue(frag(1));
            assertThat(delegate.saveCount).isEqualTo(0); // not yet flushed
            wc.enqueue(frag(2)); // triggers size flush
            // Give flush a moment
            Thread.sleep(100);
            assertThat(delegate.saveCount).isEqualTo(3);
        }
    }

    @Test
    void manualFlush(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(false)
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L);
        PackIndex packIndex = new PackIndex();
        try (FragmentWriteCache wc = new FragmentWriteCache(delegate, cfg, tmp, packIndex)) {
            wc.enqueue(frag(0));
            assertThat(delegate.saveCount).isEqualTo(0);
            wc.flush();
            assertThat(delegate.saveCount).isEqualTo(1);
        }
    }

    @Test
    void timeoutFlush(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(false)
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(100L);
        PackIndex packIndex = new PackIndex();
        try (FragmentWriteCache wc = new FragmentWriteCache(delegate, cfg, tmp, packIndex)) {
            wc.enqueue(frag(0));
            Thread.sleep(400);
            assertThat(delegate.saveCount).isGreaterThanOrEqualTo(1);
        }
    }

    @Test
    void peek(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(false)
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L);
        PackIndex packIndex = new PackIndex();
        try (FragmentWriteCache wc = new FragmentWriteCache(delegate, cfg, tmp, packIndex)) {
            Fragment f = frag(5);
            wc.enqueue(f);
            assertThat(wc.peek(id(5).toPath())).isEqualTo(f);
            assertThat(wc.peek(id(99).toPath())).isNull();
        }
    }

    @Test
    void closeFlushesRemaining(@TempDir Path tmp) throws Exception {
        MapFragmentStore delegate = new MapFragmentStore();
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(false)
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L);
        PackIndex packIndex = new PackIndex();
        FragmentWriteCache wc = new FragmentWriteCache(delegate, cfg, tmp, packIndex);
        wc.enqueue(frag(0));
        wc.close();
        assertThat(delegate.saveCount).isEqualTo(1);
    }
}
