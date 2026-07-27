package ssg.mdb.stat.api;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-transaction statistics counters. Available at {@link StatsLevel#TRANSACTION} and above.
 *
 * <p>Table-qualified counters use a key of the form {@code "snapshot/namespace/table"}.
 */
public interface TxStats {
    /** The transaction identifier these stats belong to. */
    String txId();

    AtomicLong rowsInserted();
    AtomicLong rowsUpdated();
    AtomicLong rowsDeleted();
    AtomicLong fragmentsRead();
    AtomicLong fragmentsWritten();
    AtomicLong bytesRead();
    AtomicLong bytesWritten();

    /**
     * Per-table rows-inserted counter, keyed by {@code "snapshot/namespace/table"}.
     * Creates the counter on first access.
     */
    AtomicLong tableRowsInserted(String qualifiedTable);

    /**
     * Per-table rows-deleted counter, keyed by {@code "snapshot/namespace/table"}.
     * Creates the counter on first access.
     */
    AtomicLong tableRowsDeleted(String qualifiedTable);
}
