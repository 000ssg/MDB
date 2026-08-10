package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.distributed.server.DistributedMdbServer;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Remote startup order tests.
 */
@Tag("integration")
class RemoteStartupTest {

    @TempDir Path masterDir;
    @TempDir Path remoteDir;

    static final int MASTER_PORT = 19701;
    static final int REMOTE_PORT = 19703;

    // ── 1. Remote waits for master (retries connection) ───────────────────────

    @Test
    void test1_remoteWaitsForMaster() throws Exception {
        NodeDescriptor masterDesc = new NodeDescriptor("master", "localhost", MASTER_PORT,
                NodeRole.MASTER, NodeStatus.STARTING);
        NodeDescriptor remoteDesc = new NodeDescriptor("remote-0", "localhost", REMOTE_PORT,
                NodeRole.REMOTE, NodeStatus.STARTING);
        List<NodeDescriptor> nodes = List.of(masterDesc, remoteDesc);

        // Start remote BEFORE master — it should retry and eventually connect
        DistributedConfig remoteCfg = DistributedConfig.of(remoteDesc, nodes);
        DistributedMdbServer remote = new DistributedMdbServer(remoteDir, REMOTE_PORT, remoteCfg);

        Future<?> remoteFuture = Executors.newSingleThreadExecutor().submit(() -> {
            try { remote.start(); } catch (IOException e) { throw new RuntimeException(e); }
        });

        // Give remote time to start failing
        Thread.sleep(300);

        // Start master
        DistributedConfig masterCfg = DistributedConfig.of(masterDesc, nodes);
        DistributedMdbServer master = new DistributedMdbServer(masterDir, MASTER_PORT, masterCfg);
        master.start();

        // Remote should complete within the connect timeout (30 s), so 10 s is fine
        try {
            remoteFuture.get(10, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            fail("Remote did not connect to master within timeout");
        } finally {
            remote.close();
            master.close();
        }

        assertEquals(REMOTE_PORT, remote.boundPort());
    }

    // ── 2. Master sends current snapshot during handshake ─────────────────────

    @Test
    void test2_masterSendsCurrentSnapshot() throws Exception {
        NodeDescriptor masterDesc = new NodeDescriptor("master", "localhost", MASTER_PORT + 10,
                NodeRole.MASTER, NodeStatus.STARTING);
        NodeDescriptor remoteDesc = new NodeDescriptor("remote-0", "localhost", REMOTE_PORT + 10,
                NodeRole.REMOTE, NodeStatus.STARTING);
        List<NodeDescriptor> nodes = List.of(masterDesc, remoteDesc);

        DistributedConfig masterCfg = DistributedConfig.of(masterDesc, nodes);
        DistributedMdbServer master = new DistributedMdbServer(masterDir, MASTER_PORT + 10, masterCfg);
        master.start();
        Thread.sleep(100);

        // Connect channel and do handshake
        MasterChannel ch = new MasterChannel("localhost", MASTER_PORT + 10 + 1, "test-remote");
        ch.connect();
        String snapshot = ch.handshake("_live");

        assertNotNull(snapshot, "Master should return a snapshot name");
        assertFalse(snapshot.isBlank(), "Snapshot should not be blank");

        ch.close();
        master.close();
    }

    // ── 3. Remote becomes ready and its port is bound ────────────────────────

    @Test
    void test3_remotePortBoundAfterStart() throws Exception {
        TestCluster cluster = TestCluster.master1remote(masterDir, remoteDir,
                MASTER_PORT + 20, REMOTE_PORT + 20);
        try {
            assertTrue(cluster.remote(0).boundPort() > 0,
                    "Remote should have a bound port after start");
        } finally {
            cluster.close();
        }
    }
}
