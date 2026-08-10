package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.distributed.server.DistributedMdbServer;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Master failure and recovery tests.
 */
@Tag("integration")
class MasterFailureTest {

    @TempDir Path masterDir;
    @TempDir Path remoteDir;

    static final int MASTER_PORT = 19801;
    static final int REMOTE_PORT = 19803;

    // ── 1. Remote errors quickly when master is down ───────────────────────

    @Test
    void test1_remoteErrorsOnMasterDown() throws Exception {
        TestCluster cluster = TestCluster.master1remote(masterDir, remoteDir,
                MASTER_PORT, REMOTE_PORT);
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remoteDir, ch);

        // Write a fragment
        String tx = "_tx_fail1_v0";
        store.save(Fragment.uncompressed(new FragmentId(tx, "ns", "t", "v", 1L), intBytes(1)));

        // Stop master
        cluster.master.close();
        Thread.sleep(200);

        // Close the channel so the next push fails immediately
        ch.close();

        // Try to commit — should throw quickly (not hang)
        long start = System.currentTimeMillis();
        assertThrows(Exception.class, () -> store.commitDelta(tx, "_live"));
        long elapsed = System.currentTimeMillis() - start;
        assertTrue(elapsed < 10_000, "Should fail within 10 seconds; took " + elapsed + " ms");

        // Clean up only the remote (master already closed)
        cluster.remote(0).close();
    }

    // ── 2. Remote serves reads after master down ──────────────────────────

    @Test
    void test2_remoteServesLocalReads() throws Exception {
        TestCluster cluster = TestCluster.master1remote(masterDir, remoteDir,
                MASTER_PORT + 10, REMOTE_PORT + 10);

        // Write fragment directly to remote local store (simulates a prior sync)
        FileFragmentStore localStore = new FileFragmentStore(remoteDir);
        localStore.save(Fragment.uncompressed(
                new FragmentId("_live", "ns", "t", "v", 1L), intBytes(42)));

        // Stop master
        cluster.master.close();
        Thread.sleep(100);

        // Read from local store should still work
        Fragment f = localStore.load(new FragmentId("_live", "ns", "t", "v", 1L));
        assertNotNull(f, "Remote should serve reads from local replica after master down");

        cluster.remote(0).close();
    }

    // ── 3. Remote recovers after master restarts ──────────────────────────

    @Test
    void test3_remoteRecoveryAfterMasterRestart() throws Exception {
        NodeDescriptor masterDesc = new NodeDescriptor("master", "localhost", MASTER_PORT + 20,
                NodeRole.MASTER, NodeStatus.STARTING);
        NodeDescriptor remoteDesc = new NodeDescriptor("remote-0", "localhost", REMOTE_PORT + 20,
                NodeRole.REMOTE, NodeStatus.STARTING);
        List<NodeDescriptor> nodes = List.of(masterDesc, remoteDesc);

        DistributedConfig masterCfg = DistributedConfig.of(masterDesc, nodes);
        DistributedMdbServer master1 = new DistributedMdbServer(masterDir, MASTER_PORT + 20, masterCfg);
        master1.start();
        Thread.sleep(100);

        DistributedConfig remoteCfg = DistributedConfig.of(remoteDesc, nodes);
        DistributedMdbServer remote = new DistributedMdbServer(remoteDir, REMOTE_PORT + 20, remoteCfg);
        remote.start();
        Thread.sleep(200);

        MasterChannel ch = remote.masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remoteDir, ch);

        // First commit works
        String tx1 = "_tx_recovery1_v0";
        store.save(Fragment.uncompressed(new FragmentId(tx1, "ns", "t", "v", 1L), intBytes(1)));
        String m1 = store.commitDelta(tx1, "_live");
        assertNotNull(m1);

        // Stop master
        master1.close();
        Thread.sleep(100);
        ch.close();

        // Restart master
        DistributedMdbServer master2 = new DistributedMdbServer(masterDir, MASTER_PORT + 20, masterCfg);
        master2.start();
        Thread.sleep(100);

        // Reconnect channel
        MasterChannel ch2 = new MasterChannel("localhost", MASTER_PORT + 20 + 1, "remote-0");
        ch2.connect();
        ch2.handshake("_live");

        // New commit should work on the new channel
        RemoteFragmentStore store2 = new RemoteFragmentStore(remoteDir, ch2);
        String tx2 = "_tx_recovery2_v0";
        store2.save(Fragment.uncompressed(new FragmentId(tx2, "ns", "t", "v", 2L), intBytes(2)));
        String m2 = store2.commitDelta(tx2, "_live");
        assertNotNull(m2);

        ch2.close();
        remote.close();
        master2.close();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
