package ssg.mdb.tx;

import ssg.mdb.api.FragmentId;

/**
 * Default no-op content conflict detector.
 * Content conflicts are not detected; only version-based (concurrent-commit)
 * conflicts are enforced by {@link TransactionManagerImpl}.
 *
 * Replace with a domain-specific implementation to add byte-level merge logic.
 */
public final class DefaultConflictDetector implements ConflictDetector {
    public static final DefaultConflictDetector INSTANCE = new DefaultConflictDetector();
    private DefaultConflictDetector() {}

    @Override
    public boolean isConflict(FragmentId id, byte[] txData, byte[] originalData) {
        // Dummy: never a content conflict.
        // Future: inspect txData vs originalData to detect conflicting row-range edits, etc.
        return false;
    }
}
