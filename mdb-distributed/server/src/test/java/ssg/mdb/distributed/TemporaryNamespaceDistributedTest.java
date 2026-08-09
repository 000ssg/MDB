package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.api.TemporaryNamespace;
import ssg.mdb.distributed.core.MasterChannel;
import ssg.mdb.distributed.core.RemoteFragmentStore;
import ssg.mdb.distributed.server.DistributedMdbServer;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.file.*;

import static org.assertj.core.api.Assertions.*;

/**
 * Verifies that _temp namespace fragments are never pushed to master in distributed mode.
 */
@Tag("integration")
class TemporaryNamespaceDistributedTest {

    @TempDir Path masterDir;
    @TempDir Path remoteDir;

    static final int MASTER_PORT = 19201;

    TestCluster cluster;

    @BeforeEach
    void setUp() throws IOException {
        cluster = TestCluster.master1remote(masterDir, remoteDir, MASTER_PORT, MASTER_PORT + 2);
    }

    @AfterEach
    void tearDown() throws IOException {
        cluster.close();
    }

    /**
     * A remote node inserts into both _temp and public namespaces.
     * After commit, master should have the public fragment but NOT the _temp fragment.
     */
    @Test
    void testTempDataLocalToRemoteNode() throws Exception {
        DistributedMdbServer remoteServer = cluster.remote(0);
        MasterChannel channel = remoteServer.masterChannel();
        RemoteFragmentStore remoteStore = new RemoteFragmentStore(remoteDir, channel);
        String txSnap = "_tx_temptest_v0";

        // Write public fragment
        FragmentId pubId  = new FragmentId(txSnap, "public", "events", "ts", 1L);
        remoteStore.save(Fragment.uncompressed(pubId, new byte[]{1, 2, 3}));

        // Write _temp fragment
        FragmentId tempId = new FragmentId(txSnap, TemporaryNamespace.NAME, "scratch", "v", 1L);
        remoteStore.save(Fragment.uncompressed(tempId, new byte[]{9, 8, 7}));

        // Commit delta → should push only public to master
        String merged = remoteStore.commitDelta(txSnap, "_live");
        assertThat(merged).isNotNull();

        // Master store must contain public fragment
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);
        FragmentId masterPub = new FragmentId(merged, "public", "events", "ts", 1L);
        assertThat(masterStore.exists(masterPub)).isTrue();

        // Master store must NOT contain _temp fragment
        FragmentId masterTemp = new FragmentId(merged, TemporaryNamespace.NAME, "scratch", "v", 1L);
        assertThat(masterStore.exists(masterTemp)).isFalse();
    }
}
