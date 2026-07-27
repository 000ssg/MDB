package ssg.mdb.distributed.server;

import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.*;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Master-side acceptor that listens on a dedicated port for inbound remote node connections.
 *
 * <p>When a remote node connects:
 * <ol>
 *   <li>Read CMD_NODE_READY + payload (nodeId, localSnapshot).</li>
 *   <li>Create a {@link RemoteNodeProxy} and register it with the {@link MasterCoordinator}.</li>
 *   <li>Send CMD_SYNC_SNAPSHOT with the master's current snapshot.</li>
 *   <li>Hand off subsequent reads to a dedicated handler thread.</li>
 * </ol>
 *
 * <p>In addition to CMD_PUSH_DELTA and CMD_HEARTBEAT, this acceptor handles the 2PC protocol
 * commands CMD_PREPARE_TX(22), CMD_COMMIT_PREPARED(23), CMD_ABORT_PREPARED(24), as well as
 * CMD_VACUUM_NOTIFY(25) and CMD_SYNC_NOTIFY(29).
 */
public final class RemoteNodeAcceptor implements Closeable {

    /** Tracks a prepared (but not yet committed/aborted) 2PC transaction. */
    record PreparedTx(String txSnapshot, String targetSnapshot, String nodeId, long preparedAtMs) {}

    private final int port;
    private final MasterCoordinator coordinator;
    private final String currentSnapshotName;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;

    /** Prepared transactions waiting for CMD_COMMIT_PREPARED or CMD_ABORT_PREPARED. */
    private final ConcurrentHashMap<String, PreparedTx> preparedTransactions = new ConcurrentHashMap<>();

    /**
     * Output streams of all currently connected peer handler threads.
     * Used by CMD_SYNC_NOTIFY to broadcast to every peer except the sender.
     */
    private final CopyOnWriteArrayList<OutputStream> peerStreams = new CopyOnWriteArrayList<>();

    private final ExecutorService handlers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "mdb-remote-handler");
        t.setDaemon(true);
        return t;
    });

    public RemoteNodeAcceptor(int port, MasterCoordinator coordinator, String currentSnapshotName) {
        this.port = port;
        this.coordinator = coordinator;
        this.currentSnapshotName = currentSnapshotName;
    }

    public void start() throws IOException {
        serverSocket = new ServerSocket(port);
        running = true;
        System.out.println("[RemoteNodeAcceptor] Listening for remote nodes on port " +
                serverSocket.getLocalPort());
        acceptThread = new Thread(this::acceptLoop, "mdb-remote-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int boundPort() {
        return serverSocket == null ? -1 : serverSocket.getLocalPort();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = serverSocket.accept();
                s.setTcpNoDelay(true);
                handlers.execute(() -> handleRemote(s));
            } catch (IOException e) {
                if (running) System.err.println("[RemoteNodeAcceptor] Accept error: " + e.getMessage());
            }
        }
    }

    private void handleRemote(Socket socket) {
        try {
            InputStream in   = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            // Expect CMD_NODE_READY
            Object[] frame = DistributedProtocol.readFrame(in);
            int cmd    = (int) frame[0];
            String payload = (String) frame[1];

            if (cmd != DistributedCommands.CMD_NODE_READY) {
                socket.close();
                return;
            }

            String nodeId    = DistributedProtocol.jsonString(payload, "nodeId");
            if (nodeId == null) nodeId = "remote-" + socket.getRemoteSocketAddress();

            NodeDescriptor desc = new NodeDescriptor(
                    nodeId,
                    socket.getInetAddress().getHostAddress(),
                    socket.getPort(),
                    NodeRole.REMOTE,
                    NodeStatus.READY);

            RemoteNodeProxy proxy = new RemoteNodeProxy(desc, socket);
            coordinator.addRemote(proxy);

            // Register this connection's output stream for SYNC_NOTIFY broadcasts
            peerStreams.add(out);

            // Send SYNC_SNAPSHOT
            proxy.sendSyncSnapshot(currentSnapshotName);

            // Keep connection alive: handle all distributed commands
            String finalNodeId = nodeId;
            try {
                while (!socket.isClosed() && proxy.isConnected()) {
                    Object[] f = DistributedProtocol.readFrame(in);
                    int c = (int) f[0];
                    String p = (String) f[1];

                    switch (c) {
                        case DistributedCommands.CMD_HEARTBEAT -> {
                            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_HEARTBEAT,
                                    DistributedProtocol.buildJson("pong", true));
                        }
                        case DistributedCommands.CMD_PUSH_DELTA -> {
                            String targetSnap = DistributedProtocol.jsonString(p, "targetSnapshot");
                            if (targetSnap == null) targetSnap = "_live";
                            RemoteCommitResult result =
                                    coordinator.handlePushDelta(in, targetSnap, finalNodeId);
                            String resp = DistributedProtocol.buildJson(
                                    "success", result.success(),
                                    "mergedSnapshotName",
                                    result.mergedSnapshotName() != null ? result.mergedSnapshotName() : "",
                                    "conflictFragmentId", result.conflictFragmentId(),
                                    "errorMessage",
                                    result.errorMessage() != null ? result.errorMessage() : "");
                            DistributedProtocol.writeFrame(out,
                                    DistributedCommands.CMD_COMMIT_DISTRIBUTED, resp);
                        }
                        case DistributedCommands.CMD_PREPARE_TX -> {
                            handlePrepareTx(p, finalNodeId, out);
                        }
                        case DistributedCommands.CMD_COMMIT_PREPARED -> {
                            handleCommitPrepared(p, out);
                        }
                        case DistributedCommands.CMD_ABORT_PREPARED -> {
                            handleAbortPrepared(p, out);
                        }
                        case DistributedCommands.CMD_VACUUM_NOTIFY -> {
                            System.out.println("[RemoteNodeAcceptor] CMD_VACUUM_NOTIFY from " + finalNodeId);
                            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_VACUUM_NOTIFY, "{}");
                        }
                        case DistributedCommands.CMD_SYNC_NOTIFY -> {
                            // Broadcast to all peers except sender
                            String syncJson = DistributedProtocol.buildJson("from", finalNodeId);
                            for (OutputStream peer : peerStreams) {
                                if (peer != out) {
                                    try {
                                        DistributedProtocol.writeFrame(peer,
                                                DistributedCommands.CMD_SYNC_NOTIFY, syncJson);
                                    } catch (IOException ignored) {
                                        // Peer may have disconnected; ignore
                                    }
                                }
                            }
                            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_SYNC_NOTIFY, "{}");
                        }
                        default -> {
                            // Unknown command — ignore
                        }
                    }
                }
            } finally {
                peerStreams.remove(out);
                coordinator.removeRemote(finalNodeId);
            }
        } catch (IOException e) {
            // Remote disconnected
        }
    }

    private void handlePrepareTx(String payload, String nodeId, OutputStream out) throws IOException {
        String txSnapshot     = DistributedProtocol.jsonString(payload, "txSnapshot");
        String targetSnapshot = DistributedProtocol.jsonString(payload, "targetSnapshot");
        String payloadNodeId  = DistributedProtocol.jsonString(payload, "nodeId");
        if (payloadNodeId == null) payloadNodeId = nodeId;

        if (txSnapshot == null || targetSnapshot == null) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_PREPARE_TX,
                    DistributedProtocol.buildJson("prepared", false,
                            "reason", "missing txSnapshot or targetSnapshot"));
            return;
        }

        // Track the prepared transaction
        PreparedTx prepared = new PreparedTx(txSnapshot, targetSnapshot, payloadNodeId,
                System.currentTimeMillis());
        preparedTransactions.put(txSnapshot, prepared);

        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_PREPARE_TX,
                DistributedProtocol.buildJson("prepared", true));
    }

    private void handleCommitPrepared(String payload, OutputStream out) throws IOException {
        String txSnapshot = DistributedProtocol.jsonString(payload, "txSnapshot");
        if (txSnapshot == null) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_PREPARED,
                    DistributedProtocol.buildJson("committed", false, "reason", "missing txSnapshot"));
            return;
        }

        PreparedTx prepared = preparedTransactions.remove(txSnapshot);
        if (prepared == null) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_PREPARED,
                    DistributedProtocol.buildJson("committed", false,
                            "reason", "no prepared transaction: " + txSnapshot));
            return;
        }

        try {
            RemoteCommitResult result = coordinator.commitDelta(
                    prepared.txSnapshot(), prepared.targetSnapshot(), prepared.nodeId());
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_PREPARED,
                    DistributedProtocol.buildJson("committed", result.success()));
        } catch (Exception e) {
            DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_PREPARED,
                    DistributedProtocol.buildJson("committed", false,
                            "reason", e.getMessage() != null ? e.getMessage() : "commit failed"));
        }
    }

    private void handleAbortPrepared(String payload, OutputStream out) throws IOException {
        String txSnapshot = DistributedProtocol.jsonString(payload, "txSnapshot");
        if (txSnapshot != null) {
            preparedTransactions.remove(txSnapshot);
        }
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_ABORT_PREPARED,
                DistributedProtocol.buildJson("aborted", true));
    }

    @Override
    public void close() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
        handlers.shutdown();
        try { handlers.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
