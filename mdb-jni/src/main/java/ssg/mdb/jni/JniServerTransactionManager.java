package ssg.mdb.jni;

import ssg.mdb.api.*;
import ssg.mdb.tx.*;

import java.util.UUID;

/**
 * SERVER_SIDE transaction manager backed by in-process C++ TxManager via JNI.
 * Use with {@link JniFragmentStore} configured with {@code TransactionMode.SERVER_SIDE}.
 *
 * <p>Writes to the tx snapshot are routed by wrapping the raw store in a
 * {@link TransactionalFragmentStore} with {@code TransactionMode.NONE} (routing only,
 * no mode enforcement). Commit and rollback are delegated to the C++ TxManager.
 */
public final class JniServerTransactionManager implements TransactionManager {

    private final String basePath;

    public JniServerTransactionManager(String basePath) {
        this.basePath = basePath;
    }

    @Override
    public Transaction begin(String baseSnapshot) throws MdbException {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        // startVersion=0: C++ server detects conflicts by checking if any fragment
        // was committed (version > 0) since the beginning of the server's lifetime.
        // Per-fragment conflict: only triggers if the same fragment was modified by
        // another committed tx.
        return Transactions.create(id, baseSnapshot, null, 0L);
    }

    @Override
    public Transaction beginNested(Transaction parent) throws MdbException {
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return Transactions.create(id, parent.txSnapshot(), parent, 0L);
    }

    @Override
    public void commit(Transaction tx, String targetSnapshot) throws MdbException {
        int rc = MdbNative.commitTx(basePath, tx.txSnapshot(), targetSnapshot);
        if (rc == -1) throw new ConflictException(tx.txSnapshot(), "conflict detected by C++ TxManager");
        if (rc < 0) throw new MdbStorageException("C++ commitTx returned " + rc);
    }

    @Override
    public void rollback(Transaction tx) throws MdbException {
        MdbNative.rollbackTx(basePath, tx.txSnapshot());
    }
}
