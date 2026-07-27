package ssg.mdb.tx;

import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;
import ssg.mdb.core.FragmentRegistry;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for the Transactions public factory, TransactionalFragmentStore.close(),
 * and TransactionalFragmentStore.currentTransaction().
 */
class TransactionsFactoryTest {

    static class MapStore implements FragmentStore {
        final ConcurrentHashMap<String, byte[]> data = new ConcurrentHashMap<>();
        final AtomicBoolean closed = new AtomicBoolean(false);

        @Override public void save(Fragment f)          { data.put(f.id().toPath(), f.data()); }
        @Override public Fragment load(FragmentId id)   {
            byte[] d = data.get(id.toPath()); return d == null ? null : Fragment.uncompressed(id, d);
        }
        @Override public void delete(FragmentId id)     { data.remove(id.toPath()); }
        @Override public boolean exists(FragmentId id)  { return data.containsKey(id.toPath()); }
        @Override public void close() { closed.set(true); }
    }

    // ── Transactions factory ───────────────────────────────────────────────────

    @Test
    void createTopLevelTransaction() {
        Transaction tx = Transactions.create("abc", "base", null, 5L);
        assertThat(tx.id()).isEqualTo("abc");
        assertThat(tx.baseSnapshot()).isEqualTo("base");
        assertThat(tx.parent()).isNull();
        assertThat(tx.startVersion()).isEqualTo(5L);
        assertThat(tx.txSnapshot()).contains("abc");
    }

    @Test
    void createNestedTransaction() {
        Transaction parent = Transactions.create("p1", "snap", null, 0L);
        Transaction child = Transactions.create("c1", parent.txSnapshot(), parent, 1L);
        assertThat(child.parent()).isSameAs(parent);
        assertThat(child.baseSnapshot()).isEqualTo(parent.txSnapshot());
    }

    @Test
    void writtenFragmentsInitiallyEmpty() {
        Transaction tx = Transactions.create("x", "", null, 0L);
        assertThat(tx.writtenFragments()).isEmpty();
    }

    // ── TransactionalFragmentStore.close() ────────────────────────────────────

    @Test
    void closeForwardsToDelegateClose() throws Exception {
        MapStore delegate = new MapStore();
        TransactionalFragmentStore store = new TransactionalFragmentStore(delegate);
        store.close();
        assertThat(delegate.closed.get()).isTrue();
    }

    // ── currentTransaction() ──────────────────────────────────────────────────

    @Test
    void currentTransactionNullBeforeSet() {
        TransactionalFragmentStore store = new TransactionalFragmentStore(new MapStore());
        assertThat(store.currentTransaction()).isNull();
    }

    @Test
    void currentTransactionSetAndCleared() throws Exception {
        TransactionalFragmentStore store = new TransactionalFragmentStore(new MapStore());
        TransactionManagerImpl mgr = new TransactionManagerImpl(new MapStore(), new FragmentRegistry());
        Transaction tx = mgr.begin("");
        store.withTransaction(tx);
        assertThat(store.currentTransaction()).isEqualTo(tx);
        store.withTransaction(null);
        assertThat(store.currentTransaction()).isNull();
    }

    // ── ColumnDataManager snapshot overload ──────────────────────────────────

    @Test
    void columnDataManagerWithSnapshot() throws Exception {
        MapStore raw = new MapStore();
        FragmentRegistry registry = new FragmentRegistry();
        ssg.mdb.core.ColumnDataManager mgr = new ssg.mdb.core.ColumnDataManager(
            new FragmentStore() {
                @Override public void save(Fragment f)          { raw.save(f); }
                @Override public Fragment load(FragmentId id)   { return raw.load(id); }
                @Override public void delete(FragmentId id)     { raw.delete(id); }
                @Override public boolean exists(FragmentId id)  { return raw.exists(id); }
                @Override public void close() {}
            },
            registry, 100
        );
        byte[] data = new byte[50];
        mgr.writeColumn("snap1", "ns", "tbl", "col", data, 1);
        byte[] read = mgr.readColumn("snap1", "ns", "tbl", "col");
        assertThat(read).hasSize(50);
    }
}
