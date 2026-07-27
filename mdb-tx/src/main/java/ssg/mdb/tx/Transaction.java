package ssg.mdb.tx;

import ssg.mdb.api.FragmentId;
import java.util.Set;

/**
 * Represents an open transaction.
 *
 * <ul>
 *   <li>{@link #id()} — unique identifier (used as snapshot name prefix)
 *   <li>{@link #txSnapshot()} — the snapshot where writes are staged: {@code "_tx_" + id}
 *   <li>{@link #baseSnapshot()} — the snapshot reads fall back to when a fragment was not
 *       modified in this tx (empty string = live data)
 *   <li>{@link #parent()} — non-null for nested transactions; {@code txSnapshot} of the
 *       parent becomes the {@code baseSnapshot} of the nested tx
 *   <li>{@link #startVersion()} — the global commit-version counter value captured when this
 *       tx was started; used to detect concurrent commits
 * </ul>
 */
public interface Transaction {
    String id();
    String txSnapshot();
    String baseSnapshot();
    Transaction parent();         // null for top-level
    long startVersion();
    Set<FragmentId> writtenFragments(); // fragments modified in this tx (unmodifiable view)
}
