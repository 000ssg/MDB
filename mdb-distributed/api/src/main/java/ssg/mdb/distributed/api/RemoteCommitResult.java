package ssg.mdb.distributed.api;

/**
 * Result returned by the master after a remote node pushes a delta.
 *
 * @param success              true if the delta was merged successfully
 * @param conflictFragmentId   the first fragment ID that conflicted (only meaningful when !success)
 * @param mergedSnapshotName   the merged snapshot name on the master (only meaningful when success)
 * @param errorMessage         human-readable error description (only meaningful when !success)
 */
public record RemoteCommitResult(
        boolean success,
        long conflictFragmentId,
        String mergedSnapshotName,
        String errorMessage) {

    public static RemoteCommitResult success(String mergedSnapshotName) {
        return new RemoteCommitResult(true, -1L, mergedSnapshotName, null);
    }

    public static RemoteCommitResult conflict(long conflictFragmentId) {
        return new RemoteCommitResult(false, conflictFragmentId, null,
                "Conflict on fragment " + conflictFragmentId);
    }

    public static RemoteCommitResult error(String message) {
        return new RemoteCommitResult(false, -1L, null, message);
    }
}
