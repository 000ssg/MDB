package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.ipc.*;
import ssg.mdb.tx.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;

/**
 * Functional tests for the Java server using in-process startup via {@link JavaMdbServerThread}.
 *
 * <p>No native libraries required — all pure Java.
 */
class JavaServerFunctionalTest {

    static final String NS = "ns", TBL = "tbl", COL = "col";

    private static final java.util.concurrent.atomic.AtomicInteger TEST_COUNTER =
        new java.util.concurrent.atomic.AtomicInteger(0);

    static FragmentId id(int n) { return new FragmentId("", NS, TBL, COL, n); }
    static Fragment frag(int n) { return Fragment.uncompressed(id(n), ("data_" + n).getBytes()); }

    private JavaMdbServerThread serverThread;
    private ShmemChannel channel;
    private ShmemFragmentStore shmemStore;
    private Path shmemPath;
    private MdbConfig config;

    @BeforeEach
    void setUp(@TempDir Path tmp) throws Exception {
        shmemPath = Path.of(System.getProperty("java.io.tmpdir"))
                .resolve("mdb_test_shmem_" + ProcessHandle.current().pid() + "_"
                         + TEST_COUNTER.incrementAndGet());
        Path base = tmp.resolve("data");
        Files.createDirectories(base);

        config = new MdbConfig(
            65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
            IntegrationMode.SHARED_MEMORY_IPC, shmemPath.toString(), 16L * 1024 * 1024, 4,
            base.toString(), TransactionMode.NONE
        );

        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath.toString())
            .basePath(base.toString())
            .commandSlots(4)
            .arenaSize(16L * 1024 * 1024)
            .rowsPerFragment(65535)
            .compressionMode(CompressionMode.SERVER_SIDE)
            .cacheConfig(CacheConfig.disabled())
            .workerThreads(2)
            .build();

        serverThread = new JavaMdbServerThread(server);
        serverThread.start();

        // Wait for shmem file to appear
        long deadline = System.currentTimeMillis() + 5000;
        while (!Files.exists(shmemPath) && System.currentTimeMillis() < deadline) Thread.sleep(10);
        assertThat(Files.exists(shmemPath)).isTrue();

        channel = new ShmemChannel(shmemPath.toString(), 16L * 1024 * 1024 + 256 + 4 * 512);
        shmemStore = new ShmemFragmentStore(channel, config);
    }

    @AfterEach
    void tearDown() throws Exception {
        try { if (shmemStore != null) shmemStore.close(); } catch (Exception ignored) {}
        try { if (channel != null) channel.close(); } catch (Exception ignored) {}
        if (serverThread != null) serverThread.close();
    }

    @Test
    void testSaveAndLoad() throws Exception {
        shmemStore.save(frag(0));
        Fragment loaded = shmemStore.load(id(0));
        assertThat(loaded).isNotNull();
        assertThat(loaded.data()).isEqualTo("data_0".getBytes());
    }

    @Test
    void testMultipleFragments() throws Exception {
        int n = 5;
        for (int i = 0; i < n; i++) shmemStore.save(frag(i));
        for (int i = 0; i < n; i++) {
            Fragment loaded = shmemStore.load(id(i));
            assertThat(loaded).isNotNull();
            assertThat(loaded.data()).isEqualTo(("data_" + i).getBytes());
        }
    }

    @Test
    void testLoadNotFound() throws Exception {
        assertThat(shmemStore.load(id(999))).isNull();
    }

    @Test
    void testDelete() throws Exception {
        shmemStore.save(frag(1));
        assertThat(shmemStore.load(id(1))).isNotNull();
        shmemStore.delete(id(1));
        assertThat(shmemStore.load(id(1))).isNull();
    }

    @Test
    void testExists() throws Exception {
        assertThat(shmemStore.exists(id(2))).isFalse();
        shmemStore.save(frag(2));
        assertThat(shmemStore.exists(id(2))).isTrue();
        shmemStore.delete(id(2));
        assertThat(shmemStore.exists(id(2))).isFalse();
    }

    @Test
    void testCachingStore(@TempDir Path tmp2) throws Exception {
        Path base2 = tmp2.resolve("cached");
        Files.createDirectories(base2);
        FileFragmentStore file = new FileFragmentStore(base2);
        ssg.mdb.cache.CachingFragmentStore cached = new ssg.mdb.cache.CachingFragmentStore(
            file, CacheConfig.defaults()
                .withFlushQueueMaxFragments(100)
                .withFlushQueueTimeoutMs(60_000L)
                .withPackingEnabled(false),
            base2
        );

        cached.save(frag(0));
        cached.flush();

        // First load populates the read cache
        Fragment first = cached.load(id(0));
        assertThat(first).isNotNull();

        // Delete underlying file — next load should come from read cache
        file.delete(id(0));
        Fragment fromCache = cached.load(id(0));
        assertThat(fromCache).isNotNull();
        assertThat(fromCache.data()).isEqualTo("data_0".getBytes());
        cached.close();
    }

    @Test
    void testPackFileGeneration(@TempDir Path tmp2) throws Exception {
        Path base2 = tmp2.resolve("packed");
        Files.createDirectories(base2);
        FileFragmentStore file = new FileFragmentStore(base2);
        CacheConfig cfg = CacheConfig.defaults()
            .withPackingEnabled(true)
            .withPackMinFragments(4)
            .withFlushQueueMaxFragments(100)
            .withFlushQueueTimeoutMs(60_000L);
        ssg.mdb.cache.CachingFragmentStore store = new ssg.mdb.cache.CachingFragmentStore(file, cfg, base2);

        for (int i = 0; i < 4; i++) store.save(frag(i));
        store.flush();

        try (Stream<Path> walk = Files.walk(base2)) {
            long packCount = walk.filter(p -> p.toString().endsWith(".pack")).count();
            assertThat(packCount).isGreaterThanOrEqualTo(1);
        }

        // All fragments should be loadable
        for (int i = 0; i < 4; i++) {
            assertThat(store.load(id(i))).isNotNull();
        }
        store.close();
    }

    // ── Transaction tests ──────────────────────────────────────────────────────

    private JavaMdbServer buildTxServer(Path shmem2, Path base2) {
        return JavaMdbServer.builder()
            .shmemPath(shmem2.toString())
            .basePath(base2.toString())
            .commandSlots(4)
            .arenaSize(16L * 1024 * 1024)
            .rowsPerFragment(65535)
            .compressionMode(CompressionMode.SERVER_SIDE)
            .txMode(TransactionMode.SERVER_SIDE)
            .cacheConfig(CacheConfig.disabled())
            .workerThreads(2)
            .build();
    }

    @Test
    void testCommitTxViaShmem(@TempDir Path tmp2) throws Exception {
        Path shmem2 = Path.of(System.getProperty("java.io.tmpdir")).resolve("mdb_test_shmem_tx_" + System.nanoTime());
        Path base2  = tmp2.resolve("data_tx");
        Files.createDirectories(base2);

        JavaMdbServer txServer = buildTxServer(shmem2, base2);
        try (JavaMdbServerThread st = new JavaMdbServerThread(txServer)) {
            st.start();
            long deadline = System.currentTimeMillis() + 5000;
            while (!Files.exists(shmem2) && System.currentTimeMillis() < deadline) Thread.sleep(10);

            long shmemSize = 16L * 1024 * 1024 + 256 + 4 * 512;
            MdbConfig txCfg = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmem2.toString(), 16L * 1024 * 1024, 4, base2.toString(),
                TransactionMode.SERVER_SIDE);
            try (ShmemChannel ch = new ShmemChannel(shmem2.toString(), shmemSize);
                 ShmemFragmentStore store = new ShmemFragmentStore(ch, txCfg)) {

                ShmemServerTransactionManager txMgr = new ShmemServerTransactionManager(store);
                TransactionalFragmentStore txStore = new TransactionalFragmentStore(store);

                Transaction tx = txMgr.begin("");
                txStore.withTransaction(tx);
                txStore.save(Fragment.uncompressed(
                    new FragmentId(tx.txSnapshot(), NS, TBL, COL, 42),
                    "tx_data".getBytes()));
                txStore.withTransaction(null);

                // Commit tx → should appear in live snapshot
                txMgr.commit(tx, "");

                Fragment result = store.load(new FragmentId("", NS, TBL, COL, 42));
                assertThat(result).isNotNull();
                assertThat(result.data()).isEqualTo("tx_data".getBytes());
            }
        }
    }

    @Test
    void testRollbackTxViaShmem(@TempDir Path tmp2) throws Exception {
        Path shmem2 = Path.of(System.getProperty("java.io.tmpdir")).resolve("mdb_test_shmem_rb_" + System.nanoTime());
        Path base2  = tmp2.resolve("data_rb");
        Files.createDirectories(base2);

        JavaMdbServer txServer = buildTxServer(shmem2, base2);
        try (JavaMdbServerThread st = new JavaMdbServerThread(txServer)) {
            st.start();
            long deadline = System.currentTimeMillis() + 5000;
            while (!Files.exists(shmem2) && System.currentTimeMillis() < deadline) Thread.sleep(10);

            long shmemSize = 16L * 1024 * 1024 + 256 + 4 * 512;
            MdbConfig txCfg = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmem2.toString(), 16L * 1024 * 1024, 4, base2.toString(),
                TransactionMode.SERVER_SIDE);
            try (ShmemChannel ch = new ShmemChannel(shmem2.toString(), shmemSize);
                 ShmemFragmentStore store = new ShmemFragmentStore(ch, txCfg)) {

                ShmemServerTransactionManager txMgr = new ShmemServerTransactionManager(store);
                TransactionalFragmentStore txStore = new TransactionalFragmentStore(store);

                Transaction tx = txMgr.begin("");
                txStore.withTransaction(tx);
                txStore.save(Fragment.uncompressed(
                    new FragmentId(tx.txSnapshot(), NS, TBL, COL, 43),
                    "should_not_appear".getBytes()));
                txStore.withTransaction(null);

                txMgr.rollback(tx);

                // Fragment should NOT be in live snapshot
                Fragment result = store.load(new FragmentId("", NS, TBL, COL, 43));
                assertThat(result).isNull();
            }
        }
    }

    @Test
    void testSharedStoreShmemAndTcp(@TempDir Path tmp2) throws Exception {
        Path shmem2 = Path.of(System.getProperty("java.io.tmpdir")).resolve("mdb_test_shmem_shared_" + System.nanoTime());
        Path base2  = tmp2.resolve("data_shared");
        Files.createDirectories(base2);

        JavaMdbServer sharedServer = JavaMdbServer.builder()
            .shmemPath(shmem2.toString())
            .basePath(base2.toString())
            .commandSlots(4)
            .arenaSize(16L * 1024 * 1024)
            .rowsPerFragment(65535)
            .compressionMode(CompressionMode.SERVER_SIDE)
            .tcpPort(0)
            .cacheConfig(CacheConfig.disabled())
            .workerThreads(2)
            .build();

        try (JavaMdbServerThread st = new JavaMdbServerThread(sharedServer)) {
            st.start();
            long deadline = System.currentTimeMillis() + 5000;
            while (!Files.exists(shmem2) && System.currentTimeMillis() < deadline) Thread.sleep(10);
            Thread.sleep(200); // wait for TCP

            long shmemSize = 16L * 1024 * 1024 + 256 + 4 * 512;
            MdbConfig shmemCfg = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmem2.toString(), 16L * 1024 * 1024, 4, base2.toString(),
                TransactionMode.NONE);
            MdbConfig tcpCfg = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmem2.toString(), 16L * 1024 * 1024, 4, base2.toString(),
                TransactionMode.NONE);

            try (ShmemChannel ch = new ShmemChannel(shmem2.toString(), shmemSize);
                 ShmemFragmentStore shmemSt = new ShmemFragmentStore(ch, shmemCfg);
                 TcpFragmentStore tcpSt = new TcpFragmentStore("localhost", st.boundTcpPort(), 1, tcpCfg)) {

                // Save via shmem
                shmemSt.save(Fragment.uncompressed(id(77), "shared_data".getBytes()));

                // Load via TCP — should see same data (shared store)
                Fragment loaded = tcpSt.load(id(77));
                assertThat(loaded).isNotNull();
                assertThat(loaded.data()).isEqualTo("shared_data".getBytes());
            }
        }
    }

    /**
     * GAP 1 verification: CMD_COMMIT_TX must NOT copy {@code _temp/} fragments into the live
     * snapshot.  Fragments saved under a non-{@code _temp} namespace must still be committed.
     *
     * <p>Uses the TCP server so we exercise the full {@link JavaTcpServer} → {@link JavaTxHandler}
     * → {@link ssg.mdb.tx.TransactionManagerImpl} path.
     */
    @Test
    void testCommitTxSkipsTemporaryNamespace(@TempDir Path tmp2) throws Exception {
        Path base2  = tmp2.resolve("data_temp_ns");
        Path shmem2 = Path.of(System.getProperty("java.io.tmpdir")).resolve("mdb_test_shmem_temp_ns_" + System.nanoTime());
        Files.createDirectories(base2);

        JavaMdbServer txTcpServer = JavaMdbServer.builder()
            .shmemPath(shmem2.toString())
            .basePath(base2.toString())
            .commandSlots(4)
            .arenaSize(16L * 1024 * 1024)
            .rowsPerFragment(65535)
            .compressionMode(CompressionMode.SERVER_SIDE)
            .txMode(TransactionMode.SERVER_SIDE)
            .tcpPort(0)
            .cacheConfig(CacheConfig.disabled())
            .workerThreads(2)
            .build();

        try (JavaMdbServerThread st = new JavaMdbServerThread(txTcpServer)) {
            st.start();
            Thread.sleep(200); // wait for TCP

            MdbConfig tcpCfg = new MdbConfig(65535, CompressionMode.SERVER_SIDE,
                CompressionAlgorithm.LZ4, IntegrationMode.SHARED_MEMORY_IPC,
                shmem2.toString(), 16L * 1024 * 1024, 4, base2.toString(),
                TransactionMode.SERVER_SIDE);

            try (ssg.mdb.ipc.TcpFragmentStore tcpStore =
                     new ssg.mdb.ipc.TcpFragmentStore("localhost", st.boundTcpPort(), 2, tcpCfg)) {

                String txSnap = "_tx_test_tempns_v0";

                // Fragment in a normal namespace — should be committed
                FragmentId publicFid = new FragmentId(txSnap, "public", "t1", "col1", 1L);
                tcpStore.save(Fragment.uncompressed(publicFid, "public_data".getBytes()));

                // Fragment in _temp namespace — must NOT be committed
                FragmentId tempFid = new FragmentId(txSnap, "_temp", "t2", "col2", 2L);
                tcpStore.save(Fragment.uncompressed(tempFid, "temp_data".getBytes()));

                // Issue COMMIT_TX (target = "" → _live)
                tcpStore.commitTx(txSnap, "");

                // public fragment must be in _live
                Fragment committed = tcpStore.load(new FragmentId("", "public", "t1", "col1", 1L));
                assertThat(committed).as("public fragment should be committed").isNotNull();
                assertThat(committed.data()).isEqualTo("public_data".getBytes());

                // _temp fragment must NOT be in _live
                Fragment tempCommitted = tcpStore.load(new FragmentId("", "_temp", "t2", "col2", 2L));
                assertThat(tempCommitted).as("_temp fragment must NOT be committed to _live").isNull();
            }
        }
    }

    @Test
    void testTcpViaJavaServer(@TempDir Path tmp2) throws Exception {
        Path base2 = tmp2.resolve("tcp");
        Files.createDirectories(base2);
        Path shmem2 = Path.of(System.getProperty("java.io.tmpdir")).resolve("mdb_test_shmem2_" + System.nanoTime());

        JavaMdbServer tcpServer = JavaMdbServer.builder()
            .shmemPath(shmem2.toString())
            .basePath(base2.toString())
            .commandSlots(4)
            .arenaSize(16L * 1024 * 1024)
            .rowsPerFragment(65535)
            .tcpPort(0) // ephemeral
            .cacheConfig(CacheConfig.disabled())
            .build();

        try (JavaMdbServerThread st = new JavaMdbServerThread(tcpServer)) {
            st.start();
            // Wait for TCP to start
            Thread.sleep(200);

            MdbConfig tcpConfig = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmem2.toString(), 16L * 1024 * 1024, 4, base2.toString(), TransactionMode.NONE);
            try (TcpFragmentStore tcpStore = new TcpFragmentStore("localhost", st.boundTcpPort(), 2, tcpConfig)) {
                tcpStore.save(frag(10));
                Fragment loaded = tcpStore.load(id(10));
                assertThat(loaded).isNotNull();
                assertThat(loaded.data()).isEqualTo("data_10".getBytes());
            }
        }
    }

    /**
     * GAP 3 verification: sending a distributed command (CMD_NODE_READY = 26) to the normal
     * TCP data port must return error code 99 with the message
     * {@code "DISTRIBUTED_COMMANDS_USE_COORD_PORT"}.
     */
    @Test
    void testDistributedCommandOnDataPortReturnsError99(@TempDir Path tmp2) throws Exception {
        Path base2  = tmp2.resolve("data_dist_err");
        Path shmem2 = Path.of(System.getProperty("java.io.tmpdir")).resolve("mdb_test_shmem_dist_err_" + System.nanoTime());
        Files.createDirectories(base2);

        JavaMdbServer tcpSrv = JavaMdbServer.builder()
            .shmemPath(shmem2.toString())
            .basePath(base2.toString())
            .commandSlots(4)
            .arenaSize(16L * 1024 * 1024)
            .rowsPerFragment(65535)
            .tcpPort(0)
            .cacheConfig(CacheConfig.disabled())
            .workerThreads(2)
            .build();

        try (JavaMdbServerThread st = new JavaMdbServerThread(tcpSrv)) {
            st.start();
            Thread.sleep(200);

            // Send a raw 512-byte shmem-slot-format request with CMD_NODE_READY (command=26)
            try (java.net.Socket sock = new java.net.Socket("localhost", st.boundTcpPort())) {
                sock.setSoTimeout(3_000);
                java.io.OutputStream out = sock.getOutputStream();
                java.io.InputStream in   = sock.getInputStream();

                // Build a minimal shmem-slot header with CMD_NODE_READY (26)
                byte[] req = new byte[ssg.mdb.ipc.SocketProtocol.HEADER_SIZE];
                java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(req)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
                buf.putInt(ssg.mdb.shmem.ShmemLayout.SLOT_COMMAND_TYPE, 26); // CMD_NODE_READY
                out.write(req);
                out.flush();

                // Read the response header
                byte[] resp = in.readNBytes(ssg.mdb.ipc.SocketProtocol.HEADER_SIZE);
                java.nio.ByteBuffer rb = java.nio.ByteBuffer.wrap(resp)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
                int status    = rb.getInt(ssg.mdb.shmem.ShmemLayout.SLOT_STATUS);
                int errorCode = rb.getInt(ssg.mdb.shmem.ShmemLayout.SLOT_ERROR_CODE);

                assertThat(status).isEqualTo(ssg.mdb.shmem.ShmemLayout.STATUS_ERROR);
                assertThat(errorCode).isEqualTo(99);
            }
        }
    }

}
