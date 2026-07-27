package ssg.mdb.tx;

import ssg.mdb.api.MdbException;

/**
 * Pluggable transaction manager. Inject into {@link TransactionalFragmentStore}.
 *
 * <p>If no manager is set on the store, the store delegates directly to its
 * underlying {@link ssg.mdb.api.FragmentStore} without any tx overhead.
 */
public interface TransactionManager {

    /**
     * Begin a top-level transaction on top of the given base snapshot.
     * @param baseSnapshot snapshot reads fall back to (empty string = live data)
     */
    Transaction begin(String baseSnapshot) throws MdbException;

    /**
     * Begin a nested transaction inside an existing transaction.
     * Reads not in the inner tx fall back to the parent's {@code txSnapshot}.
     */
    Transaction beginNested(Transaction parent) throws MdbException;

    /**
     * Commit the transaction.
     * Merges all written fragments from the tx snapshot into {@code targetSnapshot}.
     * For nested transactions, {@code targetSnapshot} is the parent's {@code txSnapshot}.
     *
     * @param tx             the transaction to commit
     * @param targetSnapshot snapshot to merge into (empty = live; or parent tx snapshot)
     * @throws ConflictException if a concurrent commit modified the same fragment
     */
    void commit(Transaction tx, String targetSnapshot) throws MdbException;

    /**
     * Rollback: delete all tx snapshot fragments, discard changes.
     */
    void rollback(Transaction tx) throws MdbException;
}
