package ssg.mdb.stat.api;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Server-wide statistics counters. Always present in a {@link StatsRegistry} regardless of level.
 *
 * <p>The {@link #recordOp} default method dispatches an operation into the appropriate counters.
 */
public interface ServerStats {
    AtomicLong opsTotal();
    AtomicLong bytesRead();
    AtomicLong bytesWritten();
    AtomicLong fragmentsRead();
    AtomicLong fragmentsWritten();
    AtomicLong txCommitted();
    AtomicLong txRolledBack();
    AtomicLong vacuumCount();
    AtomicLong dropCount();

    /**
     * Convenience method: increments the appropriate counters for the given operation type.
     *
     * @param type      the operation being recorded
     * @param bytes     bytes involved (0 if not applicable)
     * @param fragments number of fragments involved (0 if not applicable)
     */
    default void recordOp(OpType type, long bytes, long fragments) {
        opsTotal().incrementAndGet();
        switch (type) {
            case LOAD   -> { bytesRead().addAndGet(bytes); fragmentsRead().addAndGet(fragments); }
            case SAVE   -> { bytesWritten().addAndGet(bytes); fragmentsWritten().addAndGet(fragments); }
            case DELETE, DROP -> dropCount().incrementAndGet();
            case VACUUM -> vacuumCount().incrementAndGet();
            default -> {}
        }
    }
}
