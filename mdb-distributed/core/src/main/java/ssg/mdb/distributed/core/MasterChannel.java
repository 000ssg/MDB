package ssg.mdb.distributed.core;

import ssg.mdb.distributed.api.RemoteCommitResult;

import java.io.*;
import java.net.Socket;
import java.nio.file.Path;
import java.util.concurrent.*;

/**
 * TCP connection from one remote node to the master.
 *
 * <p>Manages:
 * <ul>
 *   <li>connect/reconnect with exponential back-off</li>
 *   <li>heartbeat thread (every 30 s)</li>
 *   <li>thread-safe {@link #pushDelta}</li>
 *   <li>clean {@link #close()}</li>
 * </ul>
 */
public final class MasterChannel implements Closeable {

    private static final int HEARTBEAT_INTERVAL_S = 30;
    private static final int CONNECT_TIMEOUT_MS   = 30_000;

    private final String masterHost;
    private final int masterPort;
    private final String localNodeId;

    private volatile Socket socket;
    private volatile InputStream in;
    private volatile OutputStream out;
    private volatile boolean closed;

    private final ScheduledExecutorService heartbeatScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "mdb-heartbeat");
                t.setDaemon(true);
                return t;
            });

    public MasterChannel(String masterHost, int masterPort, String localNodeId) {
        this.masterHost = masterHost;
        this.masterPort = masterPort;
        this.localNodeId = localNodeId;
    }

    /**
     * Attempt to connect to the master, retrying with exponential backoff for up to
     * {@link #CONNECT_TIMEOUT_MS} ms.
     */
    public void connect() throws IOException {
        long deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS;
        int delayMs = 100;
        IOException last = null;
        while (System.currentTimeMillis() < deadline && !closed) {
            try {
                Socket s = new Socket(masterHost, masterPort);
                s.setTcpNoDelay(true);
                s.setSoTimeout(60_000);
                this.socket = s;
                this.in = s.getInputStream();
                this.out = s.getOutputStream();
                startHeartbeat();
                return;
            } catch (IOException e) {
                last = e;
                try { Thread.sleep(Math.min(delayMs, 5_000)); }
                catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new IOException("Interrupted", ie); }
                delayMs = Math.min(delayMs * 2, 5_000);
            }
        }
        throw (last != null) ? last : new IOException("MasterChannel: closed before connect");
    }

    /**
     * Send CMD_NODE_READY, wait for CMD_SYNC_SNAPSHOT response.
     *
     * @param localSnapshotName the snapshot this remote currently has
     * @return the master's current snapshot name
     */
    public synchronized String handshake(String localSnapshotName) throws IOException {
        ensureConnected();
        String json = DistributedProtocol.buildJson(
                "nodeId", localNodeId,
                "localSnapshot", localSnapshotName);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_NODE_READY, json);

        Object[] frame = DistributedProtocol.readFrame(in);
        int cmd = (int) frame[0];
        String payload = (String) frame[1];
        if (cmd != DistributedCommands.CMD_SYNC_SNAPSHOT) {
            throw new IOException("Expected CMD_SYNC_SNAPSHOT (" + DistributedCommands.CMD_SYNC_SNAPSHOT +
                    ") but got " + cmd);
        }
        String masterSnapshot = DistributedProtocol.jsonString(payload, "currentSnapshot");
        return masterSnapshot != null ? masterSnapshot : "_live";
    }

    /**
     * Push a delta tx to the master and wait for the commit result.
     * Thread-safe (synchronised).
     *
     * @param txSnapshotDir directory containing the tx snapshot fragments
     * @param targetSnapshot the snapshot this delta targets (e.g. "_live")
     */
    public synchronized RemoteCommitResult pushDelta(Path txSnapshotDir, String targetSnapshot)
            throws IOException {
        ensureConnected();

        // Build header JSON
        String headerJson = DistributedProtocol.buildJson(
                "nodeId", localNodeId,
                "targetSnapshot", targetSnapshot);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_PUSH_DELTA, headerJson);

        // Write binary delta frames
        DeltaPushProtocol.writeDelta(txSnapshotDir, targetSnapshot, "", out);

        // Wait for master's response, skipping any unsolicited notifications (CMD_SYNC_NOTIFY,
        // CMD_HEARTBEAT) that may have been queued before our response arrived.
        Object[] frame = readSkippingNotifications();
        int cmd = (int) frame[0];
        String payload = (String) frame[1];

        if (cmd != DistributedCommands.CMD_COMMIT_DISTRIBUTED) {
            return RemoteCommitResult.error("Unexpected response command: " + cmd);
        }

        boolean success = DistributedProtocol.jsonBoolean(payload, "success");
        if (success) {
            String merged = DistributedProtocol.jsonString(payload, "mergedSnapshotName");
            return RemoteCommitResult.success(merged != null ? merged : targetSnapshot);
        } else {
            long conflictId = DistributedProtocol.jsonLong(payload, "conflictFragmentId");
            String errMsg   = DistributedProtocol.jsonString(payload, "errorMessage");
            if (conflictId >= 0) {
                return RemoteCommitResult.conflict(conflictId);
            }
            return RemoteCommitResult.error(errMsg != null ? errMsg : "remote commit failed");
        }
    }

    // ── 2PC protocol methods ─────────────────────────────────────────────────

    /**
     * Send CMD_PREPARE_TX to the master and wait for the prepare result.
     * Thread-safe (synchronised).
     *
     * @param txSnapshot     name of the tx-snapshot on the master to prepare
     * @param targetSnapshot snapshot to merge into on commit (e.g. {@code "_live"})
     * @return {@code true} if the master responded with {@code prepared=true}
     */
    public synchronized boolean prepareTx(String txSnapshot, String targetSnapshot) throws IOException {
        ensureConnected();
        String json = DistributedProtocol.buildJson(
                "txSnapshot", txSnapshot,
                "targetSnapshot", targetSnapshot,
                "nodeId", localNodeId);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_PREPARE_TX, json);

        Object[] frame = readSkippingNotifications();
        if ((int) frame[0] != DistributedCommands.CMD_PREPARE_TX) {
            throw new IOException("Expected CMD_PREPARE_TX response but got " + frame[0]);
        }
        return DistributedProtocol.jsonBoolean((String) frame[1], "prepared");
    }

    /**
     * Send CMD_COMMIT_PREPARED to the master and wait for the commit result.
     * Thread-safe (synchronised).
     *
     * @param txSnapshot name of the tx-snapshot to commit (must have been prepared first)
     * @return {@code true} if the master responded with {@code committed=true}
     */
    public synchronized boolean commitPrepared(String txSnapshot) throws IOException {
        ensureConnected();
        String json = DistributedProtocol.buildJson("txSnapshot", txSnapshot, "nodeId", localNodeId);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_PREPARED, json);

        Object[] frame = readSkippingNotifications();
        if ((int) frame[0] != DistributedCommands.CMD_COMMIT_PREPARED) {
            throw new IOException("Expected CMD_COMMIT_PREPARED response but got " + frame[0]);
        }
        return DistributedProtocol.jsonBoolean((String) frame[1], "committed");
    }

    /**
     * Send CMD_ABORT_PREPARED to the master and wait for the abort acknowledgement.
     * Thread-safe (synchronised).
     *
     * @param txSnapshot name of the tx-snapshot to abort
     * @return {@code true} if the master responded with {@code aborted=true}
     */
    public synchronized boolean abortPrepared(String txSnapshot) throws IOException {
        ensureConnected();
        String json = DistributedProtocol.buildJson("txSnapshot", txSnapshot, "nodeId", localNodeId);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_ABORT_PREPARED, json);

        Object[] frame = readSkippingNotifications();
        if ((int) frame[0] != DistributedCommands.CMD_ABORT_PREPARED) {
            throw new IOException("Expected CMD_ABORT_PREPARED response but got " + frame[0]);
        }
        return DistributedProtocol.jsonBoolean((String) frame[1], "aborted");
    }

    // ── internals ────────────────────────────────────────────────────────────

    /** Read frames, skipping CMD_SYNC_NOTIFY and CMD_HEARTBEAT unsolicited pushes. */
    private Object[] readSkippingNotifications() throws IOException {
        Object[] frame;
        int cmd;
        do {
            frame = DistributedProtocol.readFrame(in);
            cmd = (int) frame[0];
        } while (cmd == DistributedCommands.CMD_SYNC_NOTIFY
                || cmd == DistributedCommands.CMD_HEARTBEAT);
        return frame;
    }

    private void ensureConnected() throws IOException {
        if (socket == null || socket.isClosed()) {
            connect();
        }
    }

    private void startHeartbeat() {
        heartbeatScheduler.scheduleAtFixedRate(() -> {
            try {
                sendHeartbeat();
            } catch (IOException e) {
                System.err.println("[MasterChannel] Heartbeat failed: " + e.getMessage());
            }
        }, HEARTBEAT_INTERVAL_S, HEARTBEAT_INTERVAL_S, TimeUnit.SECONDS);
    }

    private synchronized void sendHeartbeat() throws IOException {
        if (socket == null || socket.isClosed() || closed) return;
        String json = DistributedProtocol.buildJson("nodeId", localNodeId);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_HEARTBEAT, json);
    }

    @Override
    public void close() {
        closed = true;
        heartbeatScheduler.shutdownNow();
        Socket s = this.socket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }
}
