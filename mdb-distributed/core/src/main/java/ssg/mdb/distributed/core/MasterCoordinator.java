package ssg.mdb.distributed.core;

import ssg.mdb.api.MdbException;
import ssg.mdb.distributed.api.*;
import ssg.mdb.server.FileFragmentStore;
import ssg.mdb.stat.api.StatsRegistry;

import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs on the master node.  Accepts delta pushes from remote nodes, applies conflict-free
 * merges via {@link FileFragmentStore#commitDelta}, and broadcasts notifications to all
 * other connected remotes.
 *
 * <p>This class is thread-safe.  Each inbound delta-push is processed under a per-instance
 * lock so that two concurrent pushes touching the same fragments are serialised.
 */
public final class MasterCoordinator {

    private final FileFragmentStore fragmentStore;
    private final StatsRegistry stats;
    private final NodeEventBus eventBus;
    private final Path basePath;
    private final String nodeId;

    /** All currently connected remote proxies. */
    private final List<RemoteNodeProxy> remotes = new CopyOnWriteArrayList<>();

    public MasterCoordinator(FileFragmentStore store, Path basePath,
                              StatsRegistry stats, String nodeId) {
        this.fragmentStore = store;
        this.basePath = basePath;
        this.stats = stats;
        this.nodeId = nodeId;
        this.eventBus = new NodeEventBus();
    }

    public MasterCoordinator(FileFragmentStore store, Path basePath, StatsRegistry stats) {
        this(store, basePath, stats, "master");
    }

    /**
     * Handle a CMD_PUSH_DELTA from one remote node.
     *
     * <ol>
     *   <li>Deserialise delta frames into a temp directory.</li>
     *   <li>Call {@link FileFragmentStore#commitDelta} — this creates a delta snapshot and
     *       performs hash-based conflict detection via the existing transaction machinery.</li>
     *   <li>On success: notify other remotes; record stats; return success result.</li>
     *   <li>On conflict: record stats; return conflict result.</li>
     * </ol>
     *
     * @param deltaIn        raw byte stream positioned after the CMD / protocol header
     * @param targetSnapshot the snapshot name that the delta should be merged into
     * @param originNodeId   the remote node that sent this push (used for event bus)
     */
    public synchronized RemoteCommitResult handlePushDelta(InputStream deltaIn,
                                                            String targetSnapshot,
                                                            String originNodeId) throws IOException {
        // Deserialise delta into a temp tx directory
        String txName = "_tx_dist_" + System.nanoTime();
        Path txDir;
        try {
            txDir = DeltaPushProtocol.readDelta(deltaIn, basePath, txName);
        } catch (IOException e) {
            return RemoteCommitResult.error("Failed to read delta: " + e.getMessage());
        }

        // Commit via FileFragmentStore.commitDelta (reuses existing conflict detection)
        String mergedSnapshot;
        try {
            mergedSnapshot = fragmentStore.commitDelta(txName, targetSnapshot);
        } catch (MdbException e) {
            // ConflictException or other storage error
            stats.nodeStats(originNodeId).conflictsRejected().incrementAndGet();
            eventBus.publish(originNodeId, NodeEventType.CONFLICT);
            // Try to extract fragment id from message for richer result
            return RemoteCommitResult.conflict(-1L);
        } finally {
            // Clean up temp tx dir
            deleteQuietly(txDir);
        }

        // Success
        stats.nodeStats(originNodeId).deltasPushed().incrementAndGet();
        stats.nodeStats(originNodeId).txCommitted().incrementAndGet();
        eventBus.publish(nodeId, NodeEventType.COMMIT);

        // Notify all other connected remotes
        for (RemoteNodeProxy proxy : remotes) {
            if (!originNodeId.equals(proxy.descriptor().nodeId()) && proxy.isConnected()) {
                try {
                    proxy.sendCommitNotification(mergedSnapshot);
                } catch (IOException e) {
                    System.err.println("[MasterCoordinator] Failed to notify " +
                            proxy.descriptor().nodeId() + ": " + e.getMessage());
                }
            }
        }

        return RemoteCommitResult.success(mergedSnapshot);
    }

    /**
     * Broadcast CMD_VACUUM_NOTIFY to all connected remote nodes after a vacuum on the master.
     *
     * @param snapshotName the snapshot that was vacuumed
     * @param remapping    old-fragmentId → new-fragmentId
     */
    public void broadcastVacuumNotify(String snapshotName, Map<Long, Long> remapping) {
        eventBus.publish(nodeId, NodeEventType.VACUUM);
        for (RemoteNodeProxy proxy : remotes) {
            if (proxy.isConnected()) {
                try {
                    proxy.sendVacuumNotify(snapshotName, remapping);
                } catch (IOException e) {
                    System.err.println("[MasterCoordinator] Vacuum notify failed for " +
                            proxy.descriptor().nodeId() + ": " + e.getMessage());
                }
            }
        }
    }

    /** Register a newly connected remote. */
    public void addRemote(RemoteNodeProxy proxy) {
        remotes.add(proxy);
        eventBus.publish(proxy.descriptor().nodeId(), NodeEventType.JOINED);
        System.out.println("[MasterCoordinator] Remote joined: " + proxy.descriptor().nodeId());
    }

    /** Remove a remote by nodeId (on disconnect). */
    public void removeRemote(String nodeId) {
        remotes.removeIf(p -> p.descriptor().nodeId().equals(nodeId));
        eventBus.publish(nodeId, NodeEventType.LEFT);
        System.out.println("[MasterCoordinator] Remote left: " + nodeId);
    }

    /** Returns an unmodifiable snapshot of currently connected remotes. */
    public List<RemoteNodeProxy> connectedRemotes() {
        return List.copyOf(remotes);
    }

    /** The base directory where fragment data is stored. */
    public Path basePath() { return basePath; }

    /**
     * Commit a delta that is already materialized on disk as a tx-snapshot directory.
     *
     * <p>This is used by the 2PC {@code CMD_COMMIT_PREPARED} handler after a successful
     * {@code CMD_PREPARE_TX}: the tx data has already been written to {@code txSnapshot} on the
     * master's filesystem; here we just merge it into {@code targetSnapshot}.
     *
     * @param txSnapshot     name of the tx-snapshot directory (relative to {@link #basePath()})
     * @param targetSnapshot snapshot to merge into (e.g. {@code "_live"})
     * @param originNodeId   originating node (for stats / event bus)
     * @return the merged snapshot name on success
     * @throws IOException on I/O failure
     */
    public synchronized RemoteCommitResult commitDelta(String txSnapshot, String targetSnapshot,
                                                        String originNodeId) throws IOException {
        String mergedSnapshot;
        try {
            mergedSnapshot = fragmentStore.commitDelta(txSnapshot, targetSnapshot);
        } catch (MdbException e) {
            stats.nodeStats(originNodeId).conflictsRejected().incrementAndGet();
            eventBus.publish(originNodeId, NodeEventType.CONFLICT);
            return RemoteCommitResult.conflict(-1L);
        }

        stats.nodeStats(originNodeId).deltasPushed().incrementAndGet();
        stats.nodeStats(originNodeId).txCommitted().incrementAndGet();
        eventBus.publish(nodeId, NodeEventType.COMMIT);

        for (RemoteNodeProxy proxy : remotes) {
            if (!originNodeId.equals(proxy.descriptor().nodeId()) && proxy.isConnected()) {
                try {
                    proxy.sendCommitNotification(mergedSnapshot);
                } catch (IOException e) {
                    System.err.println("[MasterCoordinator] Failed to notify " +
                            proxy.descriptor().nodeId() + ": " + e.getMessage());
                }
            }
        }

        return RemoteCommitResult.success(mergedSnapshot);
    }

    /** The internal event bus; callers can subscribe to observe cluster events. */
    public NodeEventBus eventBus() { return eventBus; }

    // ── internals ────────────────────────────────────────────────────────────

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try {
            java.nio.file.Files.walk(dir)
                .sorted(Comparator.reverseOrder())
                .forEach(p -> { try { java.nio.file.Files.deleteIfExists(p); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }
}
