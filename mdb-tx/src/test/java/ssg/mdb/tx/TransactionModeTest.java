package ssg.mdb.tx;

import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;
import ssg.mdb.api.TransactionMode;
import ssg.mdb.api.TransactionModeConflictException;
import ssg.mdb.core.FragmentRegistry;

import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;

/**
 * Unit tests for selectable transaction mode enforcement.
 * No native libraries required.
 */
class TransactionModeTest {

    static class MapFragmentStore implements FragmentStore {
        final ConcurrentHashMap<String, byte[]> data = new ConcurrentHashMap<>();
        @Override public void save(Fragment f) { data.put(f.id().toPath(), f.data()); }
        @Override public Fragment load(FragmentId id) {
            byte[] d = data.get(id.toPath());
            return d == null ? null : Fragment.uncompressed(id, d);
        }
        @Override public void delete(FragmentId id) { data.remove(id.toPath()); }
        @Override public boolean exists(FragmentId id) { return data.containsKey(id.toPath()); }
        @Override public void close() {}
    }

    TransactionManagerImpl newTxManager(FragmentStore store) {
        return new TransactionManagerImpl(store, new FragmentRegistry());
    }

    // 1. NONE mode store + client tx manager works without error
    @Test
    void testClientSideWithNoneModeWorks() throws Exception {
        MapFragmentStore raw = new MapFragmentStore();
        TransactionalFragmentStore store = new TransactionalFragmentStore(raw, TransactionMode.NONE);
        TransactionManagerImpl mgr = newTxManager(raw);
        Transaction tx = mgr.begin("");
        assertThatNoException().isThrownBy(() -> store.withTransaction(tx));
        store.withTransaction(null);
    }

    // 2. SERVER_SIDE store blocks client-side tx
    @Test
    void testServerSideModeBlocksClientTx() throws Exception {
        MapFragmentStore raw = new MapFragmentStore();
        TransactionalFragmentStore store = new TransactionalFragmentStore(raw, TransactionMode.SERVER_SIDE);
        TransactionManagerImpl mgr = newTxManager(raw);
        Transaction tx = mgr.begin("");
        assertThatThrownBy(() -> store.withTransaction(tx))
                .isInstanceOf(TransactionModeConflictException.class)
                .hasMessageContaining("SERVER_SIDE");
    }

    // 3. CLIENT_SIDE mode store allows client-side tx
    @Test
    void testClientSideModeAllowsClientTx() throws Exception {
        MapFragmentStore raw = new MapFragmentStore();
        TransactionalFragmentStore store = new TransactionalFragmentStore(raw, TransactionMode.CLIENT_SIDE);
        TransactionManagerImpl mgr = newTxManager(raw);
        Transaction tx = mgr.begin("");
        assertThatNoException().isThrownBy(() -> store.withTransaction(tx));
        store.withTransaction(null);
    }

    // 4. Clearing transaction (null) is always allowed even on SERVER_SIDE
    @Test
    void testNullTransactionAlwaysAllowed() {
        MapFragmentStore raw = new MapFragmentStore();
        TransactionalFragmentStore store = new TransactionalFragmentStore(raw, TransactionMode.SERVER_SIDE);
        assertThatNoException().isThrownBy(() -> store.withTransaction(null));
    }
}
