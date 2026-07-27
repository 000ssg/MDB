package ssg.mdb.stat.api;

/**
 * Central registry for all MDB statistics.
 *
 * <p>The active {@link StatsLevel} determines which sub-registries are live:
 * <ul>
 *   <li>{@link StatsLevel#MINIMAL} — {@link #serverStats()} returns a no-op; all others no-op.</li>
 *   <li>{@link StatsLevel#TRANSACTION} — {@link #serverStats()} and {@link #txStats} are live.</li>
 *   <li>{@link StatsLevel#NODE} — all three counters are live.</li>
 * </ul>
 */
public interface StatsRegistry {
    /** The level at which this registry was created. */
    StatsLevel level();

    /** Server-wide counters; always non-null. */
    ServerStats serverStats();

    /**
     * Returns per-transaction counters for {@code txId}.
     * Creates a new instance if none exists yet.
     * Returns a no-op implementation when {@link #level()} is {@link StatsLevel#MINIMAL}.
     */
    TxStats txStats(String txId);

    /**
     * Returns per-node counters for {@code nodeId}.
     * Creates a new instance if none exists yet.
     * Returns a no-op implementation unless {@link #level()} is {@link StatsLevel#NODE}.
     */
    NodeStats nodeStats(String nodeId);

    /** Capture an immutable snapshot of all current counter values. */
    StatsSnapshot snapshot();

    /** Reset all counters to zero and clear per-tx / per-node maps. */
    void reset();
}
