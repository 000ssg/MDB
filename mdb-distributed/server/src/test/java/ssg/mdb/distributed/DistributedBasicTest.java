package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.MasterChannel;
import ssg.mdb.distributed.core.RemoteFragmentStore;
import ssg.mdb.distributed.server.DistributedMdbServer;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Basic distributed tests: 1 master + 1 remote.
 */
@Tag("integration")
class DistributedBasicTest {

    @TempDir Path masterDir;
    @TempDir Path remoteDir;

    static final int MASTER_PORT = 19101;  // coordination port = 19102
    static final int REMOTE_PORT = 19103;

    TestCluster cluster;

    @BeforeEach
    void setUp() throws IOException {
        cluster = TestCluster.master1remote(masterDir, remoteDir, MASTER_PORT, REMOTE_PORT);
    }

    @AfterEach
    void tearDown() throws IOException {
        cluster.close();
    }

    // ── 1. Insert on remote, read on master ───────────────────────────────────

    @Test
    void test1_insertOnRemoteCommitedThenPresentOnMaster() throws Exception {
        // Write a fragment into a tx snapshot on the remote store
        RemoteFragmentStore remoteStore = remoteFragmentStore();
        String txSnap = "_tx_basic1_v0";

        FragmentId fid = new FragmentId(txSnap, "ns", "t", "v", 1L);
        byte[] payload = intBytes(new int[]{10, 20, 30});
        remoteStore.save(Fragment.uncompressed(fid, payload));

        // Commit on remote → pushes delta to master
        String merged = remoteStore.commitDelta(txSnap, "_live");
        assertNotNull(merged);

        // Read from master store directly
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        Fragment loaded = masterStore.load(new FragmentId(merged, "ns", "t", "v", 1L));
        assertNotNull(loaded, "Fragment should be visible on master after commit");
    }

    // ── 2. Read before commit not visible on master ───────────────────────────

    @Test
    void test2_readBeforeCommitNotVisible() throws Exception {
        RemoteFragmentStore remoteStore = remoteFragmentStore();
        String txSnap = "_tx_basic2_v0";

        FragmentId fid = new FragmentId(txSnap, "ns", "t", "v", 2L);
        remoteStore.save(Fragment.uncompressed(fid, intBytes(new int[]{1, 2, 3})));

        // Before commit: master should not have it
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        Fragment before = masterStore.load(new FragmentId("_live", "ns", "t", "v", 2L));
        assertNull(before, "Should not be visible before commit");

        // Commit
        String merged = remoteStore.commitDelta(txSnap, "_live");
        assertNotNull(merged);
    }

    // ── 3. Multiple commits ───────────────────────────────────────────────────

    @Test
    void test3_multipleCommits() throws Exception {
        RemoteFragmentStore remoteStore = remoteFragmentStore();

        // First commit: fragment 1
        String tx1 = "_tx_basic3a_v0";
        remoteStore.save(Fragment.uncompressed(new FragmentId(tx1, "ns", "t", "v", 1L),
                intBytes(new int[]{100})));
        String merged1 = remoteStore.commitDelta(tx1, "_live");
        assertNotNull(merged1);

        // Second commit: fragment 2
        String tx2 = "_tx_basic3b_v0";
        remoteStore.save(Fragment.uncompressed(new FragmentId(tx2, "ns", "t", "v", 2L),
                intBytes(new int[]{200})));
        String merged2 = remoteStore.commitDelta(tx2, merged1);
        assertNotNull(merged2);

        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        assertNotNull(masterStore.load(new FragmentId(merged2, "ns", "t", "v", 1L)));
        assertNotNull(masterStore.load(new FragmentId(merged2, "ns", "t", "v", 2L)));
    }

    // ── 4. Rollback not propagated ────────────────────────────────────────────

    @Test
    void test4_rollbackNotPropagated() throws Exception {
        RemoteFragmentStore remoteStore = remoteFragmentStore();
        String txSnap = "_tx_basic4_v0";

        remoteStore.save(Fragment.uncompressed(new FragmentId(txSnap, "ns", "t", "v", 1L),
                intBytes(new int[]{99})));

        // Rollback — just delete the local tx dir without committing
        deleteDir(remoteDir.resolve(txSnap));

        // Master should have nothing
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        assertNull(masterStore.load(new FragmentId("_live", "ns", "t", "v", 1L)));
    }

    // ── 5. Master usable as standalone before remote connects ─────────────────

    @Test
    void test5_masterUsableStandalone() throws Exception {
        // Write directly to master store
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        String txSnap = "_tx_master_direct_v0";
        FragmentId fid = new FragmentId(txSnap, "ns", "t", "v", 5L);
        masterStore.save(Fragment.uncompressed(fid, intBytes(new int[]{55})));
        String merged = masterStore.commitDelta(txSnap, "_live");
        assertNotNull(merged);
        assertNotNull(masterStore.load(new FragmentId(merged, "ns", "t", "v", 5L)));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private RemoteFragmentStore remoteFragmentStore() {
        DistributedMdbServer remote = cluster.remote(0);
        MasterChannel channel = remote.masterChannel();
        return new RemoteFragmentStore(remoteDir, channel);
    }

    private static byte[] intBytes(int[] values) {
        ByteBuffer bb = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int v : values) bb.putInt(v);
        return bb.array();
    }

    private static void deleteDir(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (var s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder())
             .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
        }
    }
}
