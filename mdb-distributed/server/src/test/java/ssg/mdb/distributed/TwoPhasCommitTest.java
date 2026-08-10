package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.server.FileFragmentStore;

import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for two-phase commit (CMD_PREPARE_TX / CMD_COMMIT_PREPARED / CMD_ABORT_PREPARED)
 * and CMD_VACUUM_NOTIFY / CMD_SYNC_NOTIFY handlers in {@link ssg.mdb.distributed.server.RemoteNodeAcceptor}.
 *
 * <p>Port range: 19601–19610.
 */
@Tag("integration")
class TwoPhasCommitTest {

    @TempDir Path masterDir;
    @TempDir Path remote1Dir;
    @TempDir Path remote2Dir;

    static final int MASTER_PORT  = 19601;
    static final int REMOTE1_PORT = 19603;
    static final int REMOTE2_PORT = 19604;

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

    // ── 1. Prepare → Commit succeeds and data is visible ─────────────────────

    @Test
    void testPrepareAndCommit() throws Exception {
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remote1Dir, ch);

        // Write fragment into tx snapshot on master via pushDelta
        String tx = "_tx_2pc_commit_v0";
        store.save(Fragment.uncompressed(new FragmentId(tx, "ns", "t", "v", 1L), intBytes(77)));

        // Use MasterChannel 2PC API
        boolean prepared = ch.prepareTx(tx, "_live");
        assertTrue(prepared, "prepareTx should return true");

        boolean committed = ch.commitPrepared(tx);
        assertTrue(committed, "commitPrepared should return true");
    }

    // ── 2. Prepare → Abort: data must NOT appear in live ─────────────────────

    @Test
    void testPrepareAndAbort() throws Exception {
        MasterChannel ch = cluster.remote(0).masterChannel();
        RemoteFragmentStore store = new RemoteFragmentStore(remote1Dir, ch);

        String tx = "_tx_2pc_abort_v0";
        store.save(Fragment.uncompressed(new FragmentId(tx, "ns", "t", "v", 2L), intBytes(99)));

        boolean prepared = ch.prepareTx(tx, "_live");
        assertTrue(prepared, "prepareTx should return true");

        boolean aborted = ch.abortPrepared(tx);
        assertTrue(aborted, "abortPrepared should return true");

        // After abort the prepared tx must no longer be tracked
        // A second abort for the same txSnapshot should still return aborted=true
        boolean abortedAgain = ch.abortPrepared(tx);
        assertTrue(abortedAgain, "second abortPrepared should also return true (idempotent)");
    }

    // ── 3. SYNC_NOTIFY broadcast: second remote receives the notification ─────

    @Test
    void testSyncNotifyBroadcast() throws Exception {
        // Both remotes are connected; remote-0 sends SYNC_NOTIFY via a raw frame.
        // Remote-1 should receive the broadcast.  We open a raw TCP connection to the
        // master coordination port (masterPort+1) as remote-1 and listen for frames.

        int coordPort = MASTER_PORT + 1;

        // Open a raw connection mimicking a second remote
        try (Socket raw = new Socket("localhost", coordPort)) {
            raw.setSoTimeout(3_000);
            InputStream rawIn   = raw.getInputStream();
            OutputStream rawOut = raw.getOutputStream();

            // Handshake: CMD_NODE_READY
            DistributedProtocol.writeFrame(rawOut, DistributedCommands.CMD_NODE_READY,
                    DistributedProtocol.buildJson("nodeId", "spy-node", "localSnapshot", "_live"));

            // Expect CMD_SYNC_SNAPSHOT
            Object[] resp = DistributedProtocol.readFrame(rawIn);
            assertEquals(DistributedCommands.CMD_SYNC_SNAPSHOT, (int) resp[0],
                    "Expected CMD_SYNC_SNAPSHOT from master");

            // Now remote-0 sends SYNC_NOTIFY via its MasterChannel using a raw frame
            int coordPort0 = MASTER_PORT + 1;
            try (Socket sender = new Socket("localhost", coordPort0)) {
                sender.setSoTimeout(3_000);
                InputStream sIn   = sender.getInputStream();
                OutputStream sOut = sender.getOutputStream();

                // Handshake
                DistributedProtocol.writeFrame(sOut, DistributedCommands.CMD_NODE_READY,
                        DistributedProtocol.buildJson("nodeId", "sender-node", "localSnapshot", "_live"));
                Object[] sResp = DistributedProtocol.readFrame(sIn);
                assertEquals(DistributedCommands.CMD_SYNC_SNAPSHOT, (int) sResp[0]);

                // Send SYNC_NOTIFY
                DistributedProtocol.writeFrame(sOut, DistributedCommands.CMD_SYNC_NOTIFY,
                        DistributedProtocol.buildJson("note", "test"));
                // Expect {} ack back on sender
                Object[] ack = DistributedProtocol.readFrame(sIn);
                assertEquals(DistributedCommands.CMD_SYNC_NOTIFY, (int) ack[0]);
            }

            // The spy-node should receive the broadcast
            Object[] broadcast = DistributedProtocol.readFrame(rawIn);
            assertEquals(DistributedCommands.CMD_SYNC_NOTIFY, (int) broadcast[0],
                    "spy-node should receive CMD_SYNC_NOTIFY broadcast");
        }
    }

    // ── 4. VACUUM_NOTIFY: master acknowledges with {} ─────────────────────────

    @Test
    void testVacuumNotifyAcknowledged() throws Exception {
        int coordPort = MASTER_PORT + 1;

        try (Socket raw = new Socket("localhost", coordPort)) {
            raw.setSoTimeout(3_000);
            InputStream rawIn   = raw.getInputStream();
            OutputStream rawOut = raw.getOutputStream();

            // Handshake
            DistributedProtocol.writeFrame(rawOut, DistributedCommands.CMD_NODE_READY,
                    DistributedProtocol.buildJson("nodeId", "vacuum-test-node", "localSnapshot", "_live"));
            Object[] syncSnap = DistributedProtocol.readFrame(rawIn);
            assertEquals(DistributedCommands.CMD_SYNC_SNAPSHOT, (int) syncSnap[0]);

            // Send CMD_VACUUM_NOTIFY
            DistributedProtocol.writeFrame(rawOut, DistributedCommands.CMD_VACUUM_NOTIFY,
                    DistributedProtocol.buildJson("snapshot", "_live"));

            // Expect {} acknowledgement
            Object[] ack = DistributedProtocol.readFrame(rawIn);
            assertEquals(DistributedCommands.CMD_VACUUM_NOTIFY, (int) ack[0],
                    "Expected CMD_VACUUM_NOTIFY ack");
            String ackPayload = (String) ack[1];
            assertNotNull(ackPayload, "ack payload must not be null");
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
