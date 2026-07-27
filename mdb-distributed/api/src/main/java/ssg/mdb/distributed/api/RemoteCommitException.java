package ssg.mdb.distributed.api;

/**
 * Thrown by {@code RemoteFragmentStore} when the master rejects a delta push.
 * Wraps the full {@link RemoteCommitResult} for caller inspection.
 */
public class RemoteCommitException extends RuntimeException {

    private final RemoteCommitResult result;

    public RemoteCommitException(RemoteCommitResult result) {
        super(result.errorMessage() != null ? result.errorMessage()
                : "Remote commit failed: conflict on fragment " + result.conflictFragmentId());
        this.result = result;
    }

    public RemoteCommitException(String message) {
        super(message);
        this.result = RemoteCommitResult.error(message);
    }

    public RemoteCommitException(String message, Throwable cause) {
        super(message, cause);
        this.result = RemoteCommitResult.error(message);
    }

    /** The full result returned by the master (or a synthetic error result). */
    public RemoteCommitResult result() {
        return result;
    }
}
