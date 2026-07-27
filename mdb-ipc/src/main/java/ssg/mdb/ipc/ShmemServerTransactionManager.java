package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.api.SnapshotFlushable;
import ssg.mdb.tx.*;

import java.util.UUID;

/**
 * SERVER_SIDE transaction manager that sends COMMIT_TX / ROLLBACK_TX commands
 * to the C++ shmem server via {@link ShmemFragmentStore}.
 *
 * <p>Usage: obtain a {@link ShmemFragmentStore}, create a
 * {@code ShmemServerTransactionManager} wrapping it, then use
 * {@link TransactionalFragmentStore} (with {@code TransactionMode.NONE}) for
 * routing writes to the tx snapshot. Commit/rollback via this manager.
 */
public final class ShmemServerTransactionManager implements TransactionManager {

    private final ShmemFragmentStore shmemStore;
    private final SnapshotFlushable clientCache; // may be null

    public ShmemServerTransactionManager(ShmemFragmentStore shmemStore) {
        this(shmemStore, null);
    }

    public ShmemServerTransactionManager(ShmemFragmentStore shmemStore, SnapshotFlushable clientCache) {
        this.shmemStore = shmemStore;
        this.clientCache = clientCache;
    }

    @Override
    public Transaction begin(String baseSnapshot) throws MdbException {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        // startVersion=0: per-fragment conflict detection still works correctly.
        // See design note in tx_manager.cpp.
        return Transactions.create(id, baseSnapshot, null, 0L);
    }

    @Override
    public Transaction beginNested(Transaction parent) throws MdbException {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return Transactions.create(id, parent.txSnapshot(), parent, 0L);
    }

    @Override
    public void commit(Transaction tx, String targetSnapshot) throws MdbException {
        // Flush client-side cache for tx snapshot before sending to server
        if (clientCache != null) clientCache.flushSnapshot(tx.txSnapshot());
        shmemStore.commitTx(tx.txSnapshot(), targetSnapshot);
    }

    @Override
    public void rollback(Transaction tx) throws MdbException {
        if (clientCache != null) clientCache.flushSnapshot(tx.txSnapshot());
        shmemStore.rollbackTx(tx.txSnapshot());
    }
}
