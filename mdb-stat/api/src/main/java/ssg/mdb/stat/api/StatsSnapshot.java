package ssg.mdb.stat.api;

import java.util.Map;

/**
 * Immutable point-in-time snapshot of all statistics counters.
 *
 * @param capturedAtMs wall-clock milliseconds at which this snapshot was captured
 * @param counters     map of counter name to value; names follow the convention
 *                     {@code server.<name>}, {@code tx.<txId>.<name>},
 *                     {@code node.<nodeId>.<name>}
 */
public record StatsSnapshot(long capturedAtMs, Map<String, Long> counters) {
    /** Returns the counter value for {@code key}, or 0 if absent. */
    public long get(String key) {
        return counters.getOrDefault(key, 0L);
    }
}
