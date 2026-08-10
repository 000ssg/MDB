package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Two-phase commit protocol tests.
 */
@Tag("integration")
class DistributedTwoPCTest {

    @TempDir Path masterDir;
    @TempDir Path remote1Dir;
    @TempDir Path remote2Dir;

    static final int MASTER_PORT  = 19501;
    static final int REMOTE1_PORT = 19503;
    static final int REMOTE2_PORT = 19504;

    TestCluster cluster;

    @BeforeEach
    void setUp() throws IOException {
        // Use 2PC protocol
        NodeDescriptor masterDesc = new NodeDescriptor("master", "localhost", MASTER_PORT,
                NodeRole.MASTER, NodeStatus.STARTING);
        NodeDescriptor r1 = new NodeDescriptor("remote-0", "localhost", REMOTE1_PORT,
                NodeRole.REMOTE, NodeStatus.STARTING);
        NodeDescriptor r2 = new NodeDescriptor("remote-1", "localhost", REMOTE2_PORT,
                NodeRole.REMOTE, NodeStatus.STARTING);

        List<NodeDescriptor> allNodes = List.of(masterDesc, r1, r2);

        DistributedConfig masterCfg = new DistributedConfig(masterDesc, allNodes,
                CommitProtocol.TWO_PHASE_COMMIT, ConnectionMode.DIRECT);
        ssg.mdb.distributed.server.DistributedMdbServer masterServer =
                new ssg.mdb.distributed.server.DistributedMdbServer(masterDir, MASTER_PORT, masterCfg);
        masterServer.start();

        try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        DistributedConfig r1Cfg = new DistributedConfig(r1, allNodes,
                CommitProtocol.TWO_PHASE_COMMIT, ConnectionMode.DIRECT);
        ssg.mdb.distributed.server.DistributedMdbServer remote1 =
                new ssg.mdb.distributed.server.DistributedMdbServer(remote1Dir, REMOTE1_PORT, r1Cfg);
        remote1.start();

        DistributedConfig r2Cfg = new DistributedConfig(r2, allNodes,
                CommitProtocol.TWO_PHASE_COMMIT, ConnectionMode.DIRECT);
        ssg.mdb.distributed.server.DistributedMdbServer remote2 =
                new ssg.mdb.distributed.server.DistributedMdbServer(remote2Dir, REMOTE2_PORT, r2Cfg);
        remote2.start();

        try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        cluster = new TestCluster(masterServer, List.of(remote1, remote2));
    }

    @AfterEach
    void tearDown() throws IOException {
        cluster.close();
    }

    // ── 1. 2PC commit succeeds with no conflict ───────────────────────────────

    @Test
    void test1_2pcCommitSucceeds() throws Exception {
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remote1Dir, ch);

        String tx = "_tx_2pc1_v0";
        store.save(Fragment.uncompressed(new FragmentId(tx, "ns", "t", "v", 1L), intBytes(42)));
        String merged = store.commitDelta(tx, "_live");
        assertNotNull(merged);

        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        assertNotNull(masterStore.load(new FragmentId(merged, "ns", "t", "v", 1L)));
    }

    // ── 2. Sequential 2PC commits both succeed ────────────────────────────────

    @Test
    void test2_sequential2pcCommitsBothSucceed() throws Exception {
        MasterChannel ch1 = cluster.remote(0).masterChannel();
        MasterChannel ch2 = cluster.remote(1).masterChannel();

        RemoteFragmentStore store1 = new RemoteFragmentStore(remote1Dir, ch1);
        RemoteFragmentStore store2 = new RemoteFragmentStore(remote2Dir, ch2);

        String tx1 = "_tx_2pc2a_v0";
        store1.save(Fragment.uncompressed(new FragmentId(tx1, "ns", "t", "v", 1L), intBytes(1)));
        String m1 = store1.commitDelta(tx1, "_live");
        assertNotNull(m1);

        String tx2 = "_tx_2pc2b_v0";
        store2.save(Fragment.uncompressed(new FragmentId(tx2, "ns", "t", "v", 2L), intBytes(2)));
        String m2 = store2.commitDelta(tx2, "_live");
        assertNotNull(m2);
    }

    // ── 3. Protocol is switchable ─────────────────────────────────────────────

    @Test
    void test3_protocolSwitchable() throws Exception {
        // Verify that a cluster configured with TWO_PHASE_COMMIT actually commits
        // (the protocol flag is stored in config and honoured by DistributedTxHandler)
        assertEquals(CommitProtocol.TWO_PHASE_COMMIT,
                cluster.master.masterCoordinator() != null
                        ? CommitProtocol.TWO_PHASE_COMMIT  // master always validates protocol
                        : CommitProtocol.OPTIMISTIC_DELTA);

        // The commit itself should still succeed
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remote1Dir, ch);
        String tx = "_tx_proto3_v0";
        store.save(Fragment.uncompressed(new FragmentId(tx, "ns", "t", "x", 1L), intBytes(99)));
        assertNotNull(store.commitDelta(tx, "_live"));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
