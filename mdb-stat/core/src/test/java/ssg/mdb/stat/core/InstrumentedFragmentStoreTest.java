package ssg.mdb.stat.core;

import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;
import ssg.mdb.stat.api.OpType;
import ssg.mdb.stat.api.StatsLevel;

import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for InstrumentedFragmentStore and StatsRegistryFactory.
 */
class InstrumentedFragmentStoreTest {

    /** Minimal in-memory FragmentStore for testing. */
    static class MapStore implements FragmentStore {
        final ConcurrentHashMap<String, Fragment> data = new ConcurrentHashMap<>();
        @Override public void save(Fragment f)          { data.put(f.id().toPath(), f); }
        @Override public Fragment load(FragmentId id)   { return data.get(id.toPath()); }
        @Override public void delete(FragmentId id)     { data.remove(id.toPath()); }
        @Override public boolean exists(FragmentId id)  { return data.containsKey(id.toPath()); }
        @Override public void close() {}
    }

    static FragmentId id(int n) { return new FragmentId("", "ns", "tbl", "col", n); }
    static Fragment frag(int n) { return Fragment.uncompressed(id(n), new byte[]{(byte) n}); }

    // ── InstrumentedFragmentStore ──────────────────────────────────────────────

    @Test
    void loadRecordsStats() throws Exception {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        MapStore delegate = new MapStore();
        delegate.save(frag(0));
        InstrumentedFragmentStore store = new InstrumentedFragmentStore(delegate, reg);

        Fragment loaded = store.load(id(0));
        assertThat(loaded).isNotNull();
        assertThat(reg.serverStats().bytesRead().get()).isEqualTo(1);
        assertThat(reg.serverStats().fragmentsRead().get()).isEqualTo(1);
    }

    @Test
    void loadMissDoesNotIncrementStats() throws Exception {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        InstrumentedFragmentStore store = new InstrumentedFragmentStore(new MapStore(), reg);

        Fragment loaded = store.load(id(99));
        assertThat(loaded).isNull();
        assertThat(reg.serverStats().bytesRead().get()).isEqualTo(0);
    }

    @Test
    void saveRecordsStats() throws Exception {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        InstrumentedFragmentStore store = new InstrumentedFragmentStore(new MapStore(), reg);

        store.save(frag(1));
        assertThat(reg.serverStats().bytesWritten().get()).isEqualTo(1);
        assertThat(reg.serverStats().fragmentsWritten().get()).isEqualTo(1);
    }

    @Test
    void deleteRecordsStats() throws Exception {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        MapStore delegate = new MapStore();
        delegate.save(frag(2));
        InstrumentedFragmentStore store = new InstrumentedFragmentStore(delegate, reg);

        store.delete(id(2));
        assertThat(reg.serverStats().opsTotal().get()).isEqualTo(1);
    }

    @Test
    void existsDelegatesWithoutStats() throws Exception {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        MapStore delegate = new MapStore();
        delegate.save(frag(5));
        InstrumentedFragmentStore store = new InstrumentedFragmentStore(delegate, reg);

        assertThat(store.exists(id(5))).isTrue();
        assertThat(store.exists(id(99))).isFalse();
        // exists does not record ops
        assertThat(reg.serverStats().opsTotal().get()).isEqualTo(0);
    }

    @Test
    void delegateAccessors() {
        MapStore delegate = new MapStore();
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        InstrumentedFragmentStore store = new InstrumentedFragmentStore(delegate, reg);
        assertThat(store.delegate()).isSameAs(delegate);
        assertThat(store.stats()).isSameAs(reg);
    }

    @Test
    void nullDelegateThrows() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        assertThatThrownBy(() -> new InstrumentedFragmentStore(null, reg))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullStatsThrows() {
        assertThatThrownBy(() -> new InstrumentedFragmentStore(new MapStore(), null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    // ── StatsRegistryFactory ──────────────────────────────────────────────────

    @Test
    void factoryMinimalReturnsNoOp() {
        assertThat(StatsRegistryFactory.create(StatsLevel.MINIMAL))
            .isInstanceOf(NoOpStatsRegistry.class);
    }

    @Test
    void factoryTransactionReturnsDefault() {
        assertThat(StatsRegistryFactory.create(StatsLevel.TRANSACTION))
            .isInstanceOf(DefaultStatsRegistry.class);
    }

    @Test
    void factoryNodeReturnsDefault() {
        assertThat(StatsRegistryFactory.create(StatsLevel.NODE))
            .isInstanceOf(DefaultStatsRegistry.class);
    }
}
