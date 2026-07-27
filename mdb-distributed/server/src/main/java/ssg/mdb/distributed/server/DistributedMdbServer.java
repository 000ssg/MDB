package ssg.mdb.distributed.server;

import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.server.FileFragmentStore;
import ssg.mdb.stat.api.StatsRegistry;
import ssg.mdb.stat.core.NoOpStatsRegistry;

import java.io.*;
import java.nio.file.Path;

/**
 * Top-level entry point for a distributed MDB node.
 *
 * <p>Startup modes:
 * <ul>
 *   <li><b>Standalone</b> ({@code config == null} or empty node list) — behaves exactly like a
 *       plain {@link ssg.mdb.server.JavaTcpServer}; zero distributed overhead.</li>
 *   <li><b>MASTER</b> — creates a {@link MasterCoordinator}; starts a
 *       {@link RemoteNodeAcceptor} on a dedicated port; starts the regular
 *       {@link NodeNetworkServer} for client connections.</li>
 *   <li><b>REMOTE</b> — connects to the master via {@link MasterChannel}; wraps the
 *       fragment store with {@link RemoteFragmentStore}.</li>
 * </ul>
 */
public final class DistributedMdbServer implements Closeable {

    private final Path basePath;
    private final int port;
    private final ClusterConfig config;     // null = standalone
    private final StatsRegistry stats;

    private NodeNetworkServer server;
    private MasterCoordinator masterCoordinator;
    private RemoteNodeAcceptor remoteAcceptor;
    private MasterChannel masterChannel;
    private TelemetryReporter telemetry;

    public DistributedMdbServer(Path basePath, int port, ClusterConfig config) {
        this(basePath, port, config, new NoOpStatsRegistry());
    }

    public DistributedMdbServer(Path basePath, int port, ClusterConfig config, StatsRegistry stats) {
        this.basePath = basePath;
        this.port = port;
        this.config = config;
        this.stats = stats;
    }

    public void start() throws IOException {
        if (config == null || config.allNodes().isEmpty()) {
            startStandalone();
        } else if (config.localNode().role() == NodeRole.MASTER) {
            startMaster();
        } else {
            startRemote();
        }
    }

    // ── startup modes ─────────────────────────────────────────────────────────

    private void startStandalone() throws IOException {
        System.out.println("[DistributedMdbServer] Starting in STANDALONE mode on port " + port);
        server = new NodeNetworkServer(basePath, port, null, null, NodeRole.MASTER);
        server.start();
    }

    private void startMaster() throws IOException {
        System.out.println("[DistributedMdbServer] Starting as MASTER on port " + port);
        FileFragmentStore fileStore = new FileFragmentStore(basePath);
        masterCoordinator = new MasterCoordinator(fileStore, basePath, stats,
                config.localNode().nodeId());

        server = new NodeNetworkServer(basePath, port, masterCoordinator, null, NodeRole.MASTER);
        server.start();

        // Dedicated acceptor for remote-node coordination connections on port+1.
        // Remote nodes connect here using DistributedProtocol (4+4+JSON), which is
        // incompatible with the 512-byte shmem-slot format used on the main data port.
        int coordPort = port + 1;
        remoteAcceptor = new RemoteNodeAcceptor(coordPort, masterCoordinator, "_live");
        remoteAcceptor.start();
        System.out.println("[DistributedMdbServer] MASTER ready; coordination port " + coordPort);
    }

    private void startRemote() throws IOException {
        NodeDescriptor masterDesc = config.masterNode();
        // Coordination port is masterPort + 1 (separate from the data port)
        int masterCoordPort = masterDesc.port() + 1;
        System.out.println("[DistributedMdbServer] Starting as REMOTE on port " + port +
                "; connecting to master " + masterDesc.host() + ":" + masterCoordPort +
                " (coordination)");

        masterChannel = new MasterChannel(masterDesc.host(), masterCoordPort,
                config.localNode().nodeId());
        masterChannel.connect();

        String syncedSnapshot = masterChannel.handshake("_live");
        System.out.println("[DistributedMdbServer] Handshake done; master snapshot = " + syncedSnapshot);

        RemoteFragmentStore remoteStore = new RemoteFragmentStore(basePath, masterChannel);
        server = new NodeNetworkServer(basePath, port, null, remoteStore, NodeRole.REMOTE);
        server.start();

        System.out.println("[DistributedMdbServer] REMOTE ready on port " + server.boundPort());
    }

    // ── accessors ─────────────────────────────────────────────────────────────

    public int boundPort() {
        return server == null ? -1 : server.boundPort();
    }

    public NodeRole role() {
        if (config == null || config.allNodes().isEmpty()) return NodeRole.MASTER;
        return config.localNode().role();
    }

    public MasterCoordinator masterCoordinator() { return masterCoordinator; }
    public MasterChannel masterChannel()          { return masterChannel; }
    public NodeNetworkServer server()             { return server; }

    @Override
    public void close() throws IOException {
        if (server != null) server.close();
        if (remoteAcceptor != null) remoteAcceptor.close();
        if (masterChannel != null) masterChannel.close();
        if (telemetry != null) telemetry.stop();
    }
}
