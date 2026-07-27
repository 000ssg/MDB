package ssg.mdb.distributed.core;

import ssg.mdb.distributed.api.NodeDescriptor;

import java.io.*;
import java.net.Socket;
import java.util.Map;

/**
 * Master-side handle for one connected remote node.
 *
 * <p>All send methods are thread-safe (synchronised on the output stream).
 */
public final class RemoteNodeProxy implements Closeable {

    private final NodeDescriptor descriptor;
    private final Socket socket;
    private final OutputStream out;
    private volatile boolean connected = true;

    public RemoteNodeProxy(NodeDescriptor descriptor, Socket socket) throws IOException {
        this.descriptor = descriptor;
        this.socket = socket;
        this.out = socket.getOutputStream();
    }

    /** Send CMD_SYNC_NOTIFY to inform this remote that another remote committed a delta. */
    public void sendCommitNotification(String mergedSnapshotName) throws IOException {
        String json = DistributedProtocol.buildJson(
                "mergedSnapshotName", mergedSnapshotName);
        synchronized (out) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_SYNC_NOTIFY, json);
        }
    }

    /** Send CMD_VACUUM_NOTIFY with a fragment-ID remapping. */
    public void sendVacuumNotify(String snapshotName, Map<Long, Long> remapping) throws IOException {
        StringBuilder sb = new StringBuilder("{\"snapshotName\":\"").append(snapshotName)
                .append("\",\"remapping\":{");
        boolean first = true;
        for (Map.Entry<Long, Long> e : remapping.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(e.getKey()).append("\":").append(e.getValue());
        }
        sb.append("}}");
        synchronized (out) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_VACUUM_NOTIFY, sb.toString());
        }
    }

    /** Send CMD_SYNC_SNAPSHOT during the handshake. */
    public void sendSyncSnapshot(String currentSnapshotName) throws IOException {
        String json = DistributedProtocol.buildJson("currentSnapshot", currentSnapshotName);
        synchronized (out) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_SYNC_SNAPSHOT, json);
        }
    }

    /** Send CMD_PREPARE_TX (2PC phase 1). */
    public void sendPrepareTx(String txId) throws IOException {
        String json = DistributedProtocol.buildJson("txId", txId);
        synchronized (out) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_PREPARE_TX, json);
        }
    }

    /** Send CMD_COMMIT_PREPARED (2PC phase 2 — commit). */
    public void sendCommitPrepared(String txId) throws IOException {
        String json = DistributedProtocol.buildJson("txId", txId);
        synchronized (out) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_PREPARED, json);
        }
    }

    /** Send CMD_ABORT_PREPARED (2PC phase 2 — abort). */
    public void sendAbortPrepared(String txId) throws IOException {
        String json = DistributedProtocol.buildJson("txId", txId);
        synchronized (out) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_ABORT_PREPARED, json);
        }
    }

    public NodeDescriptor descriptor() { return descriptor; }

    public boolean isConnected() { return connected && !socket.isClosed(); }

    @Override
    public void close() {
        connected = false;
        try { socket.close(); } catch (IOException ignored) {}
    }
}
