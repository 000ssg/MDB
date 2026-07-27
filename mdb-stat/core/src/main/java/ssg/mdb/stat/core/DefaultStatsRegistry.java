package ssg.mdb.stat.core;

import ssg.mdb.stat.api.*;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Full-fidelity implementation of {@link StatsRegistry}.
 *
 * <p>Thread-safe: all counters use {@link AtomicLong}; maps use {@link ConcurrentHashMap}
 * with {@link ConcurrentHashMap#computeIfAbsent} for creation.
 */
public final class DefaultStatsRegistry implements StatsRegistry {

    private final StatsLevel level;
    private volatile ServerStatsImpl serverStats;
    private volatile ConcurrentHashMap<String, TxStatsImpl> txMap;
    private volatile ConcurrentHashMap<String, NodeStatsImpl> nodeMap;

    public DefaultStatsRegistry(StatsLevel level) {
        this.level = level;
        this.serverStats = new ServerStatsImpl();
        this.txMap = new ConcurrentHashMap<>();
        this.nodeMap = new ConcurrentHashMap<>();
    }

    @Override public StatsLevel level() { return level; }
    @Override public ServerStats serverStats() { return serverStats; }

    @Override
    public TxStats txStats(String txId) {
        if (level == StatsLevel.MINIMAL) return NoOpStatsRegistry.NO_OP_TX_INSTANCE;
        return txMap.computeIfAbsent(txId, TxStatsImpl::new);
    }

    @Override
    public NodeStats nodeStats(String nodeId) {
        if (level != StatsLevel.NODE) return NoOpStatsRegistry.NO_OP_NODE_INSTANCE;
        return nodeMap.computeIfAbsent(nodeId, NodeStatsImpl::new);
    }

    @Override
    public StatsSnapshot snapshot() {
        Map<String, Long> m = new HashMap<>();
        ServerStatsImpl s = serverStats;
        m.put("server.opsTotal",         s.opsTotal.get());
        m.put("server.bytesRead",        s.bytesRead.get());
        m.put("server.bytesWritten",     s.bytesWritten.get());
        m.put("server.fragmentsRead",    s.fragmentsRead.get());
        m.put("server.fragmentsWritten", s.fragmentsWritten.get());
        m.put("server.txCommitted",      s.txCommitted.get());
        m.put("server.txRolledBack",     s.txRolledBack.get());
        m.put("server.vacuumCount",      s.vacuumCount.get());
        m.put("server.dropCount",        s.dropCount.get());

        for (Map.Entry<String, TxStatsImpl> e : txMap.entrySet()) {
            String p = "tx." + e.getKey() + ".";
            TxStatsImpl t = e.getValue();
            m.put(p + "rowsInserted",     t.rowsInserted.get());
            m.put(p + "rowsUpdated",      t.rowsUpdated.get());
            m.put(p + "rowsDeleted",      t.rowsDeleted.get());
            m.put(p + "fragmentsRead",    t.fragmentsRead.get());
            m.put(p + "fragmentsWritten", t.fragmentsWritten.get());
            m.put(p + "bytesRead",        t.bytesRead.get());
            m.put(p + "bytesWritten",     t.bytesWritten.get());
            for (Map.Entry<String, AtomicLong> te : t.tableInserted.entrySet())
                m.put(p + "table." + te.getKey() + ".rowsInserted", te.getValue().get());
            for (Map.Entry<String, AtomicLong> te : t.tableDeleted.entrySet())
                m.put(p + "table." + te.getKey() + ".rowsDeleted", te.getValue().get());
        }

        for (Map.Entry<String, NodeStatsImpl> e : nodeMap.entrySet()) {
            String p = "node." + e.getKey() + ".";
            NodeStatsImpl n = e.getValue();
            m.put(p + "deltasPushed",      n.deltasPushed.get());
            m.put(p + "conflictsRejected", n.conflictsRejected.get());
            m.put(p + "syncsSent",         n.syncsSent.get());
            m.put(p + "bytesReceived",     n.bytesReceived.get());
            m.put(p + "bytesSent",         n.bytesSent.get());
            m.put(p + "txCommitted",       n.txCommitted.get());
            m.put(p + "txRolledBack",      n.txRolledBack.get());
        }

        return new StatsSnapshot(System.currentTimeMillis(), Map.copyOf(m));
    }

    @Override
    public void reset() {
        serverStats = new ServerStatsImpl();
        txMap = new ConcurrentHashMap<>();
        nodeMap = new ConcurrentHashMap<>();
    }

    // ---- inner implementations ----

    static final class ServerStatsImpl implements ServerStats {
        final AtomicLong opsTotal         = new AtomicLong();
        final AtomicLong bytesRead        = new AtomicLong();
        final AtomicLong bytesWritten     = new AtomicLong();
        final AtomicLong fragmentsRead    = new AtomicLong();
        final AtomicLong fragmentsWritten = new AtomicLong();
        final AtomicLong txCommitted      = new AtomicLong();
        final AtomicLong txRolledBack     = new AtomicLong();
        final AtomicLong vacuumCount      = new AtomicLong();
        final AtomicLong dropCount        = new AtomicLong();

        @Override public AtomicLong opsTotal()           { return opsTotal; }
        @Override public AtomicLong bytesRead()          { return bytesRead; }
        @Override public AtomicLong bytesWritten()       { return bytesWritten; }
        @Override public AtomicLong fragmentsRead()      { return fragmentsRead; }
        @Override public AtomicLong fragmentsWritten()   { return fragmentsWritten; }
        @Override public AtomicLong txCommitted()        { return txCommitted; }
        @Override public AtomicLong txRolledBack()       { return txRolledBack; }
        @Override public AtomicLong vacuumCount()        { return vacuumCount; }
        @Override public AtomicLong dropCount()          { return dropCount; }
    }

    static final class TxStatsImpl implements TxStats {
        private final String txId;
        final AtomicLong rowsInserted     = new AtomicLong();
        final AtomicLong rowsUpdated      = new AtomicLong();
        final AtomicLong rowsDeleted      = new AtomicLong();
        final AtomicLong fragmentsRead    = new AtomicLong();
        final AtomicLong fragmentsWritten = new AtomicLong();
        final AtomicLong bytesRead        = new AtomicLong();
        final AtomicLong bytesWritten     = new AtomicLong();
        final ConcurrentHashMap<String, AtomicLong> tableInserted = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, AtomicLong> tableDeleted  = new ConcurrentHashMap<>();

        TxStatsImpl(String txId) { this.txId = txId; }

        @Override public String txId()                           { return txId; }
        @Override public AtomicLong rowsInserted()               { return rowsInserted; }
        @Override public AtomicLong rowsUpdated()                { return rowsUpdated; }
        @Override public AtomicLong rowsDeleted()                { return rowsDeleted; }
        @Override public AtomicLong fragmentsRead()              { return fragmentsRead; }
        @Override public AtomicLong fragmentsWritten()           { return fragmentsWritten; }
        @Override public AtomicLong bytesRead()                  { return bytesRead; }
        @Override public AtomicLong bytesWritten()               { return bytesWritten; }
        @Override public AtomicLong tableRowsInserted(String qt) { return tableInserted.computeIfAbsent(qt, k -> new AtomicLong()); }
        @Override public AtomicLong tableRowsDeleted(String qt)  { return tableDeleted.computeIfAbsent(qt, k -> new AtomicLong()); }
    }

    static final class NodeStatsImpl implements NodeStats {
        private final String nodeId;
        final AtomicLong deltasPushed      = new AtomicLong();
        final AtomicLong conflictsRejected = new AtomicLong();
        final AtomicLong syncsSent         = new AtomicLong();
        final AtomicLong bytesReceived     = new AtomicLong();
        final AtomicLong bytesSent         = new AtomicLong();
        final AtomicLong txCommitted       = new AtomicLong();
        final AtomicLong txRolledBack      = new AtomicLong();

        NodeStatsImpl(String nodeId) { this.nodeId = nodeId; }

        @Override public String nodeId()                    { return nodeId; }
        @Override public AtomicLong deltasPushed()          { return deltasPushed; }
        @Override public AtomicLong conflictsRejected()     { return conflictsRejected; }
        @Override public AtomicLong syncsSent()             { return syncsSent; }
        @Override public AtomicLong bytesReceived()         { return bytesReceived; }
        @Override public AtomicLong bytesSent()             { return bytesSent; }
        @Override public AtomicLong txCommitted()           { return txCommitted; }
        @Override public AtomicLong txRolledBack()          { return txRolledBack; }
    }
}
