package ssg.mdb.tx;

import ssg.mdb.api.*;
import ssg.mdb.api.TransactionMode;
import ssg.mdb.api.TransactionModeConflictException;

/**
 * A {@link FragmentStore} decorator that routes reads and writes through the
 * current transaction (if any), enabling snapshot-isolated operations.
 *
 * <h3>With an active transaction</h3>
 * <ul>
 *   <li>{@link #save}: writes to the tx snapshot ({@code _tx_<id>}); records the fragment
 *       in the transaction's written-fragment set for conflict detection at commit time.
 *   <li>{@link #load}: checks the tx snapshot first (fragment was modified in this tx),
 *       falls back to the base snapshot if not found.
 *   <li>{@link #exists}: same fallback logic as load.
 *   <li>{@link #delete}: marks the fragment as deleted in the tx snapshot.
 * </ul>
 *
 * <h3>Without a transaction</h3>
 * All calls delegate directly to the underlying store without any overhead.
 *
 * <h3>Thread safety</h3>
 * The transaction is per-instance (not ThreadLocal). If multiple threads share one
 * {@code TransactionalFragmentStore}, they share the same transaction. For per-thread
 * isolation, create one store per thread or use a ThreadLocal at the application level.
 */
public class TransactionalFragmentStore implements FragmentStore {

    private final FragmentStore delegate;
    private final TransactionMode expectedMode;
    private volatile TransactionImpl currentTx; // null = no active transaction

    /**
     * Create a store with {@link TransactionMode#NONE} (no mode enforcement).
     */
    public TransactionalFragmentStore(FragmentStore delegate) {
        this(delegate, TransactionMode.NONE);
    }

    /**
     * Create a store with the specified expected transaction mode.
     * When {@code expectedMode} is {@link TransactionMode#SERVER_SIDE}, calling
     * {@link #withTransaction(Transaction)} with a non-null transaction throws
     * {@link TransactionModeConflictException}.
     */
    public TransactionalFragmentStore(FragmentStore delegate, TransactionMode expectedMode) {
        this.delegate = delegate;
        this.expectedMode = (expectedMode != null) ? expectedMode : TransactionMode.NONE;
    }

    /** Returns the active transaction, or null. */
    public Transaction currentTransaction() { return currentTx; }

    /**
     * Set the active transaction. Pass null to clear.
     * Returns 'this' for fluent chaining.
     *
     * @throws TransactionModeConflictException if this store is configured with
     *   {@code SERVER_SIDE} mode and a non-null transaction is provided (client-side
     *   tx management is forbidden when the server owns transactions).
     */
    public TransactionalFragmentStore withTransaction(Transaction tx)
            throws TransactionModeConflictException {
        if (tx != null && expectedMode == TransactionMode.SERVER_SIDE) {
            throw new TransactionModeConflictException(
                "Cannot use client-side transaction on a SERVER_SIDE-configured store. " +
                "Use the server-side transaction manager instead.");
        }
        this.currentTx = (TransactionImpl) tx;
        return this;
    }

    @Override
    public void save(Fragment fragment) throws MdbException {
        TransactionImpl tx = currentTx;
        if (tx == null) {
            delegate.save(fragment);
            return;
        }
        // Redirect write to tx snapshot
        FragmentId txId = txFragmentId(tx, fragment.id());
        delegate.save(Fragment.uncompressed(txId, fragment.data()));
        tx.recordWrite(txId);
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        TransactionImpl tx = currentTx;
        if (tx == null) {
            return delegate.load(id);
        }
        // Check tx snapshot first
        FragmentId txId = txFragmentId(tx, id);
        if (tx.writtenFragments().contains(txId)) {
            Fragment f = delegate.load(txId);
            // null means "deleted in tx"
            return f == null ? null : Fragment.uncompressed(id, f.data());
        }
        // Fall back to base snapshot
        FragmentId baseId = new FragmentId(tx.baseSnapshot(),
                id.namespace(), id.table(), id.column(), id.fragmentId());
        Fragment f = delegate.load(baseId);
        return f == null ? null : Fragment.uncompressed(id, f.data());
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        TransactionImpl tx = currentTx;
        if (tx == null) {
            delegate.delete(id);
            return;
        }
        // Record a "delete" in the tx by saving a tombstone marker.
        // We achieve this by recording txId in writtenFragments but NOT saving to delegate.
        // At commit, load returns null -> trigger delete.
        FragmentId txId = txFragmentId(tx, id);
        tx.recordWrite(txId);
        // Ensure any previously written version in tx is gone
        delegate.delete(txId);
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        TransactionImpl tx = currentTx;
        if (tx == null) {
            return delegate.exists(id);
        }
        FragmentId txId = txFragmentId(tx, id);
        if (tx.writtenFragments().contains(txId)) {
            // Check if it's a delete (written but not present) or a save
            return delegate.exists(txId);
        }
        // Fall back to base
        FragmentId baseId = new FragmentId(tx.baseSnapshot(),
                id.namespace(), id.table(), id.column(), id.fragmentId());
        return delegate.exists(baseId);
    }

    @Override
    public void close() throws java.io.IOException {
        delegate.close();
    }

    private static FragmentId txFragmentId(Transaction tx, FragmentId id) {
        return new FragmentId(tx.txSnapshot(),
                id.namespace(), id.table(), id.column(), id.fragmentId());
    }
}
