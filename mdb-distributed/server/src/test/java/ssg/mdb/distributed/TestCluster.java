package ssg.mdb.distributed;

import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.server.DistributedMdbServer;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/**
 * Helper that creates an in-process master + remote cluster for tests.
 */
final class TestCluster implements AutoCloseable {

    static final int BASE_PORT = 19001;

    final DistributedMdbServer master;
    final List<DistributedMdbServer> remotes;

    TestCluster(DistributedMdbServer master, List<DistributedMdbServer> remotes) {
        this.master  = master;
        this.remotes = Collections.unmodifiableList(remotes);
    }

    DistributedMdbServer remote(int i) { return remotes.get(i); }

    /** 1 master + 1 remote. */
    static TestCluster master1remote(Path masterDir, Path remoteDir, int masterPort, int remotePort)
            throws IOException {
        return masterNremotes(masterDir, List.of(remoteDir), masterPort, remotePort);
    }

    /** 1 master + N remotes. masterPort is used by the master; remote ports start at remoteBasePort. */
    static TestCluster masterNremotes(Path masterDir, List<Path> remoteDirs,
                                       int masterPort, int remoteBasePort) throws IOException {
        // Build node descriptors
        NodeDescriptor masterDesc = new NodeDescriptor("master", "localhost", masterPort,
                NodeRole.MASTER, NodeStatus.STARTING);

        List<NodeDescriptor> allNodes = new ArrayList<>();
        allNodes.add(masterDesc);
        for (int i = 0; i < remoteDirs.size(); i++) {
            allNodes.add(new NodeDescriptor("remote-" + i, "localhost",
                    remoteBasePort + i, NodeRole.REMOTE, NodeStatus.STARTING));
        }

        // Start master
        DistributedConfig masterCfg = DistributedConfig.of(masterDesc, allNodes);
        DistributedMdbServer masterServer = new DistributedMdbServer(masterDir, masterPort, masterCfg);
        masterServer.start();

        // Give master a moment to bind
        try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        // Start remotes
        List<DistributedMdbServer> remoteServers = new ArrayList<>();
        for (int i = 0; i < remoteDirs.size(); i++) {
            NodeDescriptor remoteDesc = allNodes.get(i + 1);
            DistributedConfig remoteCfg = DistributedConfig.of(remoteDesc, allNodes);
            DistributedMdbServer remote = new DistributedMdbServer(remoteDirs.get(i),
                    remoteBasePort + i, remoteCfg);
            remote.start();
            remoteServers.add(remote);
        }

        // Wait for remotes to finish handshake
        try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        return new TestCluster(masterServer, remoteServers);
    }

    @Override
    public void close() {
        for (DistributedMdbServer r : remotes) { try { r.close(); } catch (IOException ignored) {} }
        try { master.close(); } catch (IOException ignored) {}
    }
}
