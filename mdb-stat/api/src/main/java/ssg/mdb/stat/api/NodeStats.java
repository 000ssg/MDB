package ssg.mdb.stat.api;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-node statistics counters for distributed MDB deployments.
 * Available at {@link StatsLevel#NODE} only.
 */
public interface NodeStats {
    /** The node identifier these stats belong to. */
    String nodeId();

    AtomicLong deltasPushed();
    AtomicLong conflictsRejected();
    AtomicLong syncsSent();
    AtomicLong bytesReceived();
    AtomicLong bytesSent();
    AtomicLong txCommitted();
    AtomicLong txRolledBack();
}
