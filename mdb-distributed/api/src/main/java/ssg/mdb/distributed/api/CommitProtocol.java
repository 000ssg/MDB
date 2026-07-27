package ssg.mdb.distributed.api;

/**
 * Commit protocol used when a remote node pushes a delta to the master.
 *
 * <ul>
 *   <li>{@link #OPTIMISTIC_DELTA} — remote commits locally, pushes delta; master merges and
 *       rejects on hash conflict (first-writer-wins).</li>
 *   <li>{@link #TWO_PHASE_COMMIT} — master acquires a prepare lock across all remotes before
 *       committing, guaranteeing global atomicity at the cost of additional round-trips.</li>
 * </ul>
 */
public enum CommitProtocol {
    OPTIMISTIC_DELTA,
    TWO_PHASE_COMMIT
}
