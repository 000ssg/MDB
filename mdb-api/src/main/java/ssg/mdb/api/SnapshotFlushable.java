package ssg.mdb.api;

/**
 * Implemented by stores that support flushing a specific snapshot's pending writes to disk.
 *
 * <p>Used by transaction managers to ensure write-behind-cached fragments are persisted
 * before a commit or rollback is processed.
 */
public interface SnapshotFlushable {

    /**
     * Flush all pending writes for the given snapshot to the underlying store.
     *
     * @param snapshot the snapshot name (as returned by {@link ssg.mdb.tx.Transaction#txSnapshot()})
     */
    void flushSnapshot(String snapshot) throws MdbException;
}
