package ssg.mdb.distributed.server;

import ssg.mdb.api.*;
import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.server.FileFragmentStore;
import ssg.mdb.server.JavaTcpServer;

import java.io.*;
import java.net.Socket;
import java.nio.file.Path;
import java.util.Map;

/**
 * Extends {@link JavaTcpServer} to handle distributed commands 20–28.
 *
 * <p>The base server handles the standard command set (0–16). This class overrides
 * {@link #handleExtendedCommand} to route the distributed protocol commands to either
 * the {@link MasterCoordinator} (if this node is the MASTER) or the
 * {@link RemoteFragmentStore} (if REMOTE).
 */
public class NodeNetworkServer extends JavaTcpServer {

    private final MasterCoordinator masterCoordinator;  // null if REMOTE
    private final RemoteFragmentStore remoteStore;       // null if MASTER
    private final NodeRole role;

    /**
     * Create a node-aware TCP server.
     *
     * @param basePath            fragment store root
     * @param port                TCP port to bind
     * @param masterCoordinator   non-null if this node is MASTER
     * @param remoteStore         non-null if this node is REMOTE
     * @param role                MASTER or REMOTE
     */
    public NodeNetworkServer(Path basePath, int port,
                              MasterCoordinator masterCoordinator,
                              RemoteFragmentStore remoteStore,
                              NodeRole role) {
        super(port,
              remoteStore != null ? remoteStore : new FileFragmentStore(basePath),
              remoteStore != null ? remoteStore : new FileFragmentStore(basePath),
              null,     // txHandler — distributed tx lifecycle goes through DistributedTxHandler
              CompressionMode.SERVER_SIDE);
        this.masterCoordinator = masterCoordinator;
        this.remoteStore = remoteStore;
        this.role = role;
    }

    /**
     * Handle distributed commands 20–28.
     *
     * <p>Called by {@link JavaTcpServer#handleConnection} via the hook added to the base class.
     */
    @Override
    protected boolean handleExtendedCommand(int cmd, Socket client,
                                             InputStream in, OutputStream out) throws IOException {
        switch (cmd) {
            case DistributedCommands.CMD_PUSH_DELTA -> {
                if (masterCoordinator == null) {
                    writeDistError(out, "CMD_PUSH_DELTA not handled on REMOTE node");
                    return true;
                }
                // Read header JSON (the MasterChannel writes it as a separate DistributedProtocol frame
                // before the binary delta frames; but here we already consumed the cmd from the outer
                // shmem-slot readResponseHeader. In the distributed protocol the remote uses a raw TCP
                // connection dedicated to distributed commands, so the full frame is read here.)
                handlePushDelta(in, out);
                return true;
            }
            case DistributedCommands.CMD_NODE_READY -> {
                if (masterCoordinator == null) {
                    writeDistError(out, "CMD_NODE_READY not handled on REMOTE node");
                    return true;
                }
                handleNodeReady(in, out, client);
                return true;
            }
            case DistributedCommands.CMD_HEARTBEAT -> {
                // Echo heartbeat back
                String json = DistributedProtocol.buildJson("pong", true);
                DistributedProtocol.writeFrame(out, DistributedCommands.CMD_HEARTBEAT, json);
                return true;
            }
            case DistributedCommands.CMD_VACUUM_NOTIFY -> {
                // Remote receives a vacuum notification from master — log it
                String payload = DistributedProtocol.readPayload(in);
                System.out.println("[NodeNetworkServer] Received VACUUM_NOTIFY: " + payload);
                return true;
            }
            case DistributedCommands.CMD_SYNC_SNAPSHOT,
                 DistributedCommands.CMD_COMMIT_DISTRIBUTED,
                 DistributedCommands.CMD_PREPARE_TX,
                 DistributedCommands.CMD_COMMIT_PREPARED,
                 DistributedCommands.CMD_ABORT_PREPARED -> {
                // These are responses sent BY the master TO the remote.
                // They should not arrive as inbound commands on the server socket.
                writeDistError(out, "Unexpected inbound command: " + cmd);
                return true;
            }
            default -> { return false; }
        }
    }

    // ── handlers ─────────────────────────────────────────────────────────────

    private void handlePushDelta(InputStream in, OutputStream out) throws IOException {
        // The raw delta stream starts with the binary frame count (DeltaPushProtocol format).
        // The MasterChannel wrote: header JSON frame (already consumed as cmd+payload) then
        // the binary delta frames directly.
        // We need the targetSnapshot from the header. The RemoteNodeAcceptor reads NODE_READY
        // separately. For CMD_PUSH_DELTA arriving on the main server port we read the
        // header payload first.
        String headerPayload = DistributedProtocol.readPayload(in);
        String targetSnapshot = DistributedProtocol.jsonString(headerPayload, "targetSnapshot");
        String originNodeId   = DistributedProtocol.jsonString(headerPayload, "nodeId");
        if (targetSnapshot == null) targetSnapshot = "_live";

        RemoteCommitResult result = masterCoordinator.handlePushDelta(in, targetSnapshot,
                originNodeId != null ? originNodeId : "unknown");

        String responseJson = DistributedProtocol.buildJson(
                "success", result.success(),
                "mergedSnapshotName", result.mergedSnapshotName() != null ? result.mergedSnapshotName() : "",
                "conflictFragmentId", result.conflictFragmentId(),
                "errorMessage", result.errorMessage() != null ? result.errorMessage() : "");
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_DISTRIBUTED, responseJson);
    }

    private void handleNodeReady(InputStream in, OutputStream out, Socket client) throws IOException {
        String payload  = DistributedProtocol.readPayload(in);
        String nodeId   = DistributedProtocol.jsonString(payload, "nodeId");
        String localSnap = DistributedProtocol.jsonString(payload, "localSnapshot");

        NodeDescriptor desc = new NodeDescriptor(
                nodeId != null ? nodeId : "remote-" + client.getRemoteSocketAddress(),
                client.getInetAddress().getHostAddress(),
                client.getPort(),
                NodeRole.REMOTE,
                NodeStatus.READY);

        RemoteNodeProxy proxy = new RemoteNodeProxy(desc, client);
        masterCoordinator.addRemote(proxy);

        // Send current snapshot back
        proxy.sendSyncSnapshot("_live");
    }

    private void writeDistError(OutputStream out, String message) throws IOException {
        String json = DistributedProtocol.buildJson("error", message);
        DistributedProtocol.writeFrame(out, DistributedCommands.CMD_COMMIT_DISTRIBUTED, json);
    }

    public NodeRole role() { return role; }
}
