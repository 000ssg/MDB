package ssg.mdb.distributed.core;

import ssg.mdb.api.MdbException;
import ssg.mdb.distributed.api.CommitProtocol;
import ssg.mdb.distributed.api.RemoteCommitException;
import ssg.mdb.distributed.api.RemoteCommitResult;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Wraps the transaction commit lifecycle on a distributed node.
 *
 * <p>On a REMOTE node:
 * <ul>
 *   <li>Writes go to the local {@link RemoteFragmentStore}.</li>
 *   <li>On commit, the delta is pushed to the master via {@link MasterChannel}.</li>
 *   <li>On conflict the master returns a failure result; this class translates it to a
 *       {@link RemoteCommitException}.</li>
 * </ul>
 *
 * <p>On a MASTER node (no {@code MasterChannel}):
 * <ul>
 *   <li>Commit goes directly to {@link ssg.mdb.server.FileFragmentStore#commitDelta}.</li>
 * </ul>
 */
public final class DistributedTxHandler {

    private final RemoteFragmentStore remoteStore;  // null on master
    private final CommitProtocol commitProtocol;

    public DistributedTxHandler(RemoteFragmentStore remoteStore, CommitProtocol commitProtocol) {
        this.remoteStore = remoteStore;
        this.commitProtocol = commitProtocol;
    }

    /**
     * Commit a transaction.
     *
     * @param txSnapshot     the tx snapshot containing changed fragments
     * @param targetSnapshot the snapshot to merge into
     * @return the merged/delta snapshot name
     * @throws RemoteCommitException on conflict or master error
     * @throws MdbException          on local I/O error
     */
    public String commitTx(String txSnapshot, String targetSnapshot) throws MdbException {
        if (remoteStore == null) {
            throw new IllegalStateException("DistributedTxHandler: no remote store configured");
        }
        return remoteStore.commitDelta(txSnapshot, targetSnapshot);
    }

    /**
     * Roll back a transaction by deleting the tx snapshot directory.
     *
     * @param txSnapshot the tx snapshot to discard
     */
    public void rollbackTx(String txSnapshot) {
        if (remoteStore == null) return;
        Path dir = Path.of(txSnapshot);
        try {
            if (java.nio.file.Files.exists(dir)) {
                java.nio.file.Files.walk(dir)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> { try { java.nio.file.Files.deleteIfExists(p); } catch (IOException ignored) {} });
            }
        } catch (IOException ignored) {}
    }

    public CommitProtocol commitProtocol() { return commitProtocol; }
}
