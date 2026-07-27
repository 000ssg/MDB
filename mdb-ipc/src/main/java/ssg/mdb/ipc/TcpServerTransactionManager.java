package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.api.SnapshotFlushable;
import ssg.mdb.tx.*;

import java.util.UUID;

/**
 * SERVER_SIDE transaction manager that sends COMMIT_TX / ROLLBACK_TX commands
 * to the C++ server via {@link TcpFragmentStore}.
 */
public final class TcpServerTransactionManager implements TransactionManager {

    private final TcpFragmentStore tcpStore;
    private final SnapshotFlushable clientCache; // may be null

    public TcpServerTransactionManager(TcpFragmentStore tcpStore) {
        this(tcpStore, null);
    }

    public TcpServerTransactionManager(TcpFragmentStore tcpStore, SnapshotFlushable clientCache) {
        this.tcpStore = tcpStore;
        this.clientCache = clientCache;
    }

    @Override
    public Transaction begin(String baseSnapshot) throws MdbException {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return Transactions.create(id, baseSnapshot, null, 0L);
    }

    @Override
    public Transaction beginNested(Transaction parent) throws MdbException {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return Transactions.create(id, parent.txSnapshot(), parent, 0L);
    }

    @Override
    public void commit(Transaction tx, String targetSnapshot) throws MdbException {
        if (clientCache != null) clientCache.flushSnapshot(tx.txSnapshot());
        tcpStore.commitTx(tx.txSnapshot(), targetSnapshot);
    }

    @Override
    public void rollback(Transaction tx) throws MdbException {
        if (clientCache != null) clientCache.flushSnapshot(tx.txSnapshot());
        tcpStore.rollbackTx(tx.txSnapshot());
    }
}
