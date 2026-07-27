package ssg.mdb.tx;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;
import ssg.mdb.api.TemporaryNamespace;
import ssg.mdb.core.FragmentRegistry;

import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests that _temp namespace fragments are excluded from commit/delta-push.
 */
class TemporaryNamespaceTest {

    /** Simple in-memory FragmentStore for tx testing. */
    static class MapFragmentStore implements FragmentStore {
        final ConcurrentHashMap<String, byte[]> data = new ConcurrentHashMap<>();

        @Override public void save(Fragment f)          { data.put(f.id().toPath(), f.data()); }
        @Override public Fragment load(FragmentId id)   {
            byte[] d = data.get(id.toPath());
            return d == null ? null : Fragment.uncompressed(id, d);
        }
        @Override public void delete(FragmentId id)     { data.remove(id.toPath()); }
        @Override public boolean exists(FragmentId id)  { return data.containsKey(id.toPath()); }
        @Override public void close() {}
    }

    MapFragmentStore rawStore;
    TransactionManagerImpl txManager;
    FragmentRegistry registry;

    @BeforeEach void setUp() {
        rawStore  = new MapFragmentStore();
        registry  = new FragmentRegistry();
        txManager = new TransactionManagerImpl(rawStore, registry);
    }

    private static FragmentId id(String snapshot, String ns, String col, int idx) {
        return new FragmentId(snapshot, ns, "tbl", col, idx);
    }

    // ── 1. _temp fragments are NOT committed to live ──────────────────────────

    @Test
    void testTempFragmentsSkippedOnCommit() throws Exception {
        Transaction tx = txManager.begin("_live");

        // Write to public and _temp
        FragmentId pubId  = id(tx.txSnapshot(), "public",  "col1", 0);
        FragmentId tempId = id(tx.txSnapshot(), "_temp",   "col1", 0);

        rawStore.save(Fragment.uncompressed(pubId,  new byte[]{1}));
        rawStore.save(Fragment.uncompressed(tempId, new byte[]{2}));
        ((TransactionImpl) tx).recordWrite(pubId);
        ((TransactionImpl) tx).recordWrite(tempId);

        txManager.commit(tx, "_live");

        // public fragment must appear in _live
        FragmentId livePublic = id("_live", "public", "col1", 0);
        assertThat(rawStore.load(livePublic)).isNotNull();
        assertThat(rawStore.load(livePublic).data()).containsExactly(1);

        // _temp fragment must NOT appear in _live
        FragmentId liveTemp = id("_live", "_temp", "col1", 0);
        assertThat(rawStore.load(liveTemp)).isNull();
    }

    // ── 2. _temp fragments are cleaned up on rollback ─────────────────────────

    @Test
    void testTempFragmentsCleanedOnRollback() throws Exception {
        Transaction tx = txManager.begin("_live");

        FragmentId tempId = id(tx.txSnapshot(), "_temp", "col1", 0);
        rawStore.save(Fragment.uncompressed(tempId, new byte[]{7}));
        ((TransactionImpl) tx).recordWrite(tempId);

        txManager.rollback(tx);

        // Fragment must be gone from store
        assertThat(rawStore.exists(tempId)).isFalse();
    }

}
