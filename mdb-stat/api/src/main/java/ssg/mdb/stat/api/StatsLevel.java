package ssg.mdb.stat.api;

/**
 * Controls the granularity of statistics collection.
 *
 * <ul>
 *   <li>{@link #MINIMAL} — no-op registry; zero overhead.</li>
 *   <li>{@link #TRANSACTION} — server-wide + per-transaction counters.</li>
 *   <li>{@link #NODE} — server-wide + per-transaction + per-node counters.</li>
 * </ul>
 */
public enum StatsLevel {
    MINIMAL,
    TRANSACTION,
    NODE
}
