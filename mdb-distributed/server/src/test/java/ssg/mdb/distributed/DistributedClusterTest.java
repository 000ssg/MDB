package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.core.*;
import ssg.mdb.distributed.server.DistributedMdbServer;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cluster tests: 1 master + 5 remotes.
 */
@Tag("integration")
class DistributedClusterTest {

    @TempDir Path masterDir;

    List<Path> remoteDirs;

    static final int MASTER_PORT      = 19301;
    static final int REMOTE_BASE_PORT = 19303;
    static final int NUM_REMOTES      = 5;

    TestCluster cluster;

    @BeforeEach
    void setUp(@TempDir Path r0, @TempDir Path r1, @TempDir Path r2,
               @TempDir Path r3, @TempDir Path r4) throws IOException {
        remoteDirs = List.of(r0, r1, r2, r3, r4);
        cluster = TestCluster.masterNremotes(masterDir, remoteDirs, MASTER_PORT, REMOTE_BASE_PORT);
    }

    @AfterEach
    void tearDown() throws IOException {
        cluster.close();
    }

    // ── 1. All remotes can write ──────────────────────────────────────────────

    @Test
    void test1_allRemotesCanWrite() throws Exception {
        List<String> mergedSnapshots = new ArrayList<>();

        for (int i = 0; i < NUM_REMOTES; i++) {
            MasterChannel ch = cluster.remote(i).masterChannel();
            RemoteFragmentStore store = new RemoteFragmentStore(remoteDirs.get(i), ch);

            String tx = "_tx_cluster1_r" + i + "_v0";
            // Each remote writes to a distinct fragment id
            long fragId = i + 1;
            store.save(Fragment.uncompressed(
                    new FragmentId(tx, "ns", "t", "v" + i, fragId), intBytes(i * 10)));
            String merged = store.commitDelta(tx, "_live");
            assertNotNull(merged, "Remote " + i + " commit should succeed");
            mergedSnapshots.add(merged);
        }

        // All merges happened — master has 5 delta snapshots
        assertEquals(NUM_REMOTES, mergedSnapshots.size());
        long distinct = mergedSnapshots.stream().distinct().count();
        assertEquals(NUM_REMOTES, distinct, "Each commit should produce a distinct snapshot name");
    }

    // ── 2. Concurrent writes to different tables ──────────────────────────────

    @Test
    void test2_concurrentWritesDifferentTables() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done  = new CountDownLatch(NUM_REMOTES);
        AtomicInteger successes = new AtomicInteger(0);

        for (int i = 0; i < NUM_REMOTES; i++) {
            final int idx = i;
            MasterChannel ch = cluster.remote(i).masterChannel();
            RemoteFragmentStore store = new RemoteFragmentStore(remoteDirs.get(i), ch);

            Thread t = new Thread(() -> {
                try {
                    start.await();
                    String tx = "_tx_cluster2_r" + idx + "_v0";
                    store.save(Fragment.uncompressed(
                            new FragmentId(tx, "ns", "table" + idx, "v", 1L), intBytes(idx)));
                    store.commitDelta(tx, "_live");
                    successes.incrementAndGet();
                } catch (Exception e) {
                    System.err.println("Remote " + idx + " error: " + e.getMessage());
                } finally {
                    done.countDown();
                }
            });
            t.setDaemon(true);
            t.start();
        }

        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS), "Timed out");
        assertEquals(NUM_REMOTES, successes.get(), "All remotes should succeed with different tables");
    }

    // ── 3. Concurrent writes to same table ───────────────────────────────────

    @Test
    void test3_concurrentWritesSameTable_allSucceedOrConflict() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done  = new CountDownLatch(NUM_REMOTES);
        AtomicInteger successes = new AtomicInteger(0);

        for (int i = 0; i < NUM_REMOTES; i++) {
            final int idx = i;
            MasterChannel ch = cluster.remote(i).masterChannel();
            RemoteFragmentStore store = new RemoteFragmentStore(remoteDirs.get(i), ch);

            Thread t = new Thread(() -> {
                try {
                    start.await();
                    String tx = "_tx_cluster3_r" + idx + "_v0";
                    // All write to different fragments in the same table
                    store.save(Fragment.uncompressed(
                            new FragmentId(tx, "ns", "shared", "v", (long)(idx + 1)), intBytes(idx)));
                    store.commitDelta(tx, "_live");
                    successes.incrementAndGet();
                } catch (Exception ignored) {
                    // Some may conflict — that's expected
                } finally {
                    done.countDown();
                }
            });
            t.setDaemon(true);
            t.start();
        }

        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS), "Timed out");
        assertTrue(successes.get() >= 1, "At least one remote should commit successfully");
        assertTrue(successes.get() <= NUM_REMOTES, "Cannot have more successes than remotes");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
