package ssg.mdb.tx;

/**
 * Public factory for creating {@link Transaction} instances.
 * Allows external modules (mdb-jni, mdb-ipc) to create transactions
 * without depending on the package-private {@link TransactionImpl} constructor.
 */
public final class Transactions {

    private Transactions() {}

    /**
     * Create a new transaction.
     *
     * @param id            unique identifier
     * @param baseSnapshot  snapshot reads fall back to (empty = live data)
     * @param parent        parent transaction, or null for top-level
     * @param startVersion  the global version when this tx was started (for conflict detection)
     */
    public static Transaction create(String id, String baseSnapshot,
                                     Transaction parent, long startVersion) {
        return new TransactionImpl(id, baseSnapshot, parent, startVersion);
    }
}
