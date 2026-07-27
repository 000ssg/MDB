package ssg.mdb.tx;

import ssg.mdb.api.FragmentId;

/**
 * Extension point for byte-level conflict detection during transaction commit.
 *
 * <p>Called after the version-based conflict check passes (no concurrent commit
 * on the same fragment). Allows domain-specific merge logic: e.g., two transactions
 * that each append to a column could be merged without conflict, while two that
 * overwrite the same row range always conflict.
 *
 * <p>The default implementation ({@link DefaultConflictDetector}) always returns
 * {@code false} (no content conflict), deferring entirely to version-based detection.
 */
public interface ConflictDetector {

    /**
     * @param id           the fragment being committed
     * @param txData       the fragment bytes produced by the committing transaction
     * @param originalData the fragment bytes that existed in the base snapshot when the
     *                     transaction started (null if the fragment did not exist then)
     * @return true if a content-level conflict is detected and the commit should be aborted
     */
    boolean isConflict(FragmentId id, byte[] txData, byte[] originalData);
}
