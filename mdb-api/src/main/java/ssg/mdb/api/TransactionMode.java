package ssg.mdb.api;

/**
 * Selects which side is responsible for transaction management.
 *
 * <ul>
 *   <li>{@link #NONE} — no transaction support (default, preserves existing behaviour)
 *   <li>{@link #CLIENT_SIDE} — Java-side transaction manager ({@code mdb-tx} module).
 *       The server must have {@code NONE} configured; attempting CLIENT_SIDE against a
 *       SERVER_SIDE server throws {@link TransactionModeConflictException}.
 *   <li>{@link #SERVER_SIDE} — C++ handles begin/commit/rollback. The client must not
 *       wrap the store in a {@code TransactionalFragmentStore} with an active transaction
 *       manager; attempting to do so throws {@link TransactionModeConflictException}.
 * </ul>
 */
public enum TransactionMode {
    NONE,
    CLIENT_SIDE,
    SERVER_SIDE
}
