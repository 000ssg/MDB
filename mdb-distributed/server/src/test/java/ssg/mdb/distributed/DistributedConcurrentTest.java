package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.distributed.core.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Concurrent write tests: 1 master + 3 remotes, 10 threads per remote.
 */
@Tag("integration")
class DistributedConcurrentTest {

    @TempDir Path masterDir;
    @TempDir Path r0Dir;
    @TempDir Path r1Dir;
    @TempDir Path r2Dir;

    static final int MASTER_PORT      = 19601;
    static final int REMOTE_BASE_PORT = 19603;
    static final int NUM_REMOTES      = 3;
    static final int THREADS_PER_REMOTE = 10;

    TestCluster cluster;

    @BeforeEach
    void setUp() throws IOException {
        cluster = TestCluster.masterNremotes(masterDir,
                List.of(r0Dir, r1Dir, r2Dir), MASTER_PORT, REMOTE_BASE_PORT);
    }

    @AfterEach
    void tearDown() throws IOException {
        cluster.close();
    }

    @Test
    void test1_concurrentCommitsFromMultipleRemotes() throws Exception {
        List<Path> remoteDirs = List.of(r0Dir, r1Dir, r2Dir);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch  = new CountDownLatch(NUM_REMOTES * THREADS_PER_REMOTE);
        AtomicInteger successes   = new AtomicInteger(0);
        AtomicInteger errors      = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(NUM_REMOTES * THREADS_PER_REMOTE);

        for (int r = 0; r < NUM_REMOTES; r++) {
            final int remoteIdx = r;
            MasterChannel ch = cluster.remote(r).masterChannel();

            for (int t = 0; t < THREADS_PER_REMOTE; t++) {
                final int threadIdx = t;
                pool.submit(() -> {
                    try {
                        startLatch.await();
                        RemoteFragmentStore store =
                                new RemoteFragmentStore(remoteDirs.get(remoteIdx), ch);
                        String tx = "_tx_conc_r" + remoteIdx + "_t" + threadIdx + "_v0";
                        // Each thread writes to a unique fragment to avoid collisions
                        long fragId = (long)(remoteIdx * THREADS_PER_REMOTE + threadIdx + 1);
                        store.save(Fragment.uncompressed(
                                new FragmentId(tx, "ns", "t", "v", fragId),
                                intBytes(remoteIdx * 1000 + threadIdx)));
                        store.commitDelta(tx, "_live");
                        successes.incrementAndGet();
                    } catch (Exception e) {
                        errors.incrementAndGet();
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }
        }

        startLatch.countDown();
        assertTrue(doneLatch.await(30, TimeUnit.SECONDS), "Timed out waiting for concurrent commits");
        pool.shutdownNow();

        System.out.println("[DistributedConcurrentTest] successes=" + successes.get()
                + " errors=" + errors.get());
        assertTrue(successes.get() >= NUM_REMOTES,
                "At least one commit per remote should succeed; got " + successes.get());
        assertEquals(0, errors.get(), "No unexpected errors: " + errors.get());
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }
}
