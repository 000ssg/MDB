package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Vacuum tests: 1 master + 2 remotes.
 */
@Tag("integration")
class DistributedVacuumTest {

    @TempDir Path masterDir;
    @TempDir Path remote1Dir;
    @TempDir Path remote2Dir;

    static final int MASTER_PORT  = 19401;
    static final int REMOTE1_PORT = 19403;
    static final int REMOTE2_PORT = 19404;

    TestCluster cluster;

    @BeforeEach
    void setUp() throws IOException {
        cluster = TestCluster.masterNremotes(masterDir,
                List.of(remote1Dir, remote2Dir), MASTER_PORT, REMOTE1_PORT);
    }

    @AfterEach
    void tearDown() throws IOException {
        cluster.close();
    }

    // ── 1. Vacuum on master succeeds ─────────────────────────────────────────

    @Test
    void test1_vacuumOnMasterSucceeds() throws Exception {
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);

        // Create table schema
        TableDescriptor td = new TableDescriptor("ns", "t", List.of(
                ColumnDescriptor.builder("v", ColumnType.INT).build()));
        masterStore.tableDescriptorStore().save("_live", td);

        // Write fragments with gaps: 1, 3, 7
        for (long id : new long[]{1, 3, 7}) {
            masterStore.save(Fragment.uncompressed(
                    new FragmentId("_live", "ns", "t", "v", id), intBytes((int)id)));
        }

        VacuumResult result = masterStore.vacuum(VacuumRequest.table("_live", "ns", "t"));
        assertEquals(1, result.tablesProcessed());

        // After vacuum ids should be 1, 2, 3
        assertTrue(masterStore.exists(new FragmentId("_live", "ns", "t", "v", 1L)));
        assertTrue(masterStore.exists(new FragmentId("_live", "ns", "t", "v", 2L)));
        assertTrue(masterStore.exists(new FragmentId("_live", "ns", "t", "v", 3L)));
        assertFalse(masterStore.exists(new FragmentId("_live", "ns", "t", "v", 7L)));
    }

    // ── 2. Remote cannot vacuum ───────────────────────────────────────────────

    @Test
    void test2_remoteCannotVacuum() throws Exception {
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remote1Dir, ch);

        assertThrows(UnsupportedOperationException.class,
                () -> store.vacuum(VacuumRequest.db("_live")));
    }

    // ── 3. Fragment IDs consistent after vacuum + new insert ─────────────────

    @Test
    void test3_insertAfterVacuumConsistent() throws Exception {
        FileFragmentStore masterStore = new FileFragmentStore(masterDir);

        TableDescriptor td = new TableDescriptor("ns", "t2", List.of(
                ColumnDescriptor.builder("x", ColumnType.INT).build()));
        masterStore.tableDescriptorStore().save("_live", td);

        // Insert fragment
        masterStore.save(Fragment.uncompressed(
                new FragmentId("_live", "ns", "t2", "x", 1L), intBytes(100)));

        // Vacuum
        VacuumResult r = masterStore.vacuum(VacuumRequest.table("_live", "ns", "t2"));
        assertEquals(1, r.tablesProcessed());

        // Insert more via remote
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore remoteStore = new RemoteFragmentStore(remote1Dir, ch);
        String tx = "_tx_vacuum3_v0";
        remoteStore.save(Fragment.uncompressed(
                new FragmentId(tx, "ns", "t2", "x", 2L), intBytes(200)));
        String merged = remoteStore.commitDelta(tx, "_live");
        assertNotNull(merged);

        // Verify both fragments accessible on master
        assertNotNull(masterStore.load(new FragmentId("_live", "ns", "t2", "x", 1L)));
        assertNotNull(masterStore.load(new FragmentId(merged, "ns", "t2", "x", 2L)));
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
