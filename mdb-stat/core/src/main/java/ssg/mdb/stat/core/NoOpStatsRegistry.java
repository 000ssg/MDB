package ssg.mdb.stat.core;

import ssg.mdb.stat.api.*;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * No-op implementation of {@link StatsRegistry}. Used at {@link StatsLevel#MINIMAL}.
 *
 * <p>All counters exist (no NPE risk) but recording operations has no meaningful effect on
 * business logic. The read/write overhead is essentially zero — no maps, no contention.
 */
public final class NoOpStatsRegistry implements StatsRegistry {

    private static final ServerStats NO_OP_SERVER = new NoOpServerStats();
    private static final TxStats NO_OP_TX = new NoOpTxStats("noop");
    private static final NodeStats NO_OP_NODE = new NoOpNodeStats("noop");

    // package-accessible singletons for use by DefaultStatsRegistry
    static final TxStats NO_OP_TX_INSTANCE = NO_OP_TX;
    static final NodeStats NO_OP_NODE_INSTANCE = NO_OP_NODE;

    @Override public StatsLevel level() { return StatsLevel.MINIMAL; }
    @Override public ServerStats serverStats() { return NO_OP_SERVER; }
    @Override public TxStats txStats(String txId) { return NO_OP_TX; }
    @Override public NodeStats nodeStats(String nodeId) { return NO_OP_NODE; }
    @Override public StatsSnapshot snapshot() { return new StatsSnapshot(System.currentTimeMillis(), Map.of()); }
    @Override public void reset() {}

    // ---- inner no-op impls ----

    static final class NoOpServerStats implements ServerStats {
        private final AtomicLong zero = new AtomicLong(0);
        @Override public AtomicLong opsTotal()           { return zero; }
        @Override public AtomicLong bytesRead()          { return zero; }
        @Override public AtomicLong bytesWritten()       { return zero; }
        @Override public AtomicLong fragmentsRead()      { return zero; }
        @Override public AtomicLong fragmentsWritten()   { return zero; }
        @Override public AtomicLong txCommitted()        { return zero; }
        @Override public AtomicLong txRolledBack()       { return zero; }
        @Override public AtomicLong vacuumCount()        { return zero; }
        @Override public AtomicLong dropCount()          { return zero; }
    }

    static final class NoOpTxStats implements TxStats {
        private final String txId;
        private final AtomicLong zero = new AtomicLong(0);
        NoOpTxStats(String txId) { this.txId = txId; }
        @Override public String txId()                           { return txId; }
        @Override public AtomicLong rowsInserted()               { return zero; }
        @Override public AtomicLong rowsUpdated()                { return zero; }
        @Override public AtomicLong rowsDeleted()                { return zero; }
        @Override public AtomicLong fragmentsRead()              { return zero; }
        @Override public AtomicLong fragmentsWritten()           { return zero; }
        @Override public AtomicLong bytesRead()                  { return zero; }
        @Override public AtomicLong bytesWritten()               { return zero; }
        @Override public AtomicLong tableRowsInserted(String qt) { return zero; }
        @Override public AtomicLong tableRowsDeleted(String qt)  { return zero; }
    }

    static final class NoOpNodeStats implements NodeStats {
        private final String nodeId;
        private final AtomicLong zero = new AtomicLong(0);
        NoOpNodeStats(String nodeId) { this.nodeId = nodeId; }
        @Override public String nodeId()                    { return nodeId; }
        @Override public AtomicLong deltasPushed()          { return zero; }
        @Override public AtomicLong conflictsRejected()     { return zero; }
        @Override public AtomicLong syncsSent()             { return zero; }
        @Override public AtomicLong bytesReceived()         { return zero; }
        @Override public AtomicLong bytesSent()             { return zero; }
        @Override public AtomicLong txCommitted()           { return zero; }
        @Override public AtomicLong txRolledBack()          { return zero; }
    }
}
