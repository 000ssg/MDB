package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.shmem.ShmemLayout;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Performance benchmarks for multi-client scenarios.
 *
 * Cases:
 *  1. TCP-only: N TCP clients, each with own connection pool, concurrent saves + loads
 *  2. Mixed: some shmem + some TCP
 *  3. UDP-only: small fragments (4000 rows)
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MultiClientBenchmarkTest {

    // 2000 rows * 4 bytes = 8000 bytes + 512 header = 8512 < macOS UDP maxdgram (9216)
    static final int[] FRAG_ROWS_SMALL = {2000};
    static final int[] FRAG_ROWS_TCP   = {16384, 32768};
    static final int ROW_SIZE = 4;
    static final List<String> resultLines = new CopyOnWriteArrayList<>();

    private Path tempDir;
    private MdbConfig config;
    private ShmemServerProcess server;
    private ShmemChannel channel;
    private int tcpPort;
    private int udpPort;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_mcbench_");
        String shmemPath = System.getProperty("java.io.tmpdir")
                + "/mdb_mcbench_shmem_" + ProcessHandle.current().pid() + "_" + System.nanoTime();
        config = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmemPath,
                256L * 1024 * 1024, 128, tempDir.toString(), TransactionMode.NONE);
        server = new ShmemServerProcess(config).withTcpPort(0).withUdpPort(0);
        server.start();
        tcpPort = server.getBoundTcpPort();
        udpPort = server.getBoundUdpPort();
        long totalSize = ShmemLayout.HEADER_SIZE
                + (long) config.commandSlots() * ShmemLayout.SLOT_SIZE
                + config.arenaSize();
        channel = new ShmemChannel(config.shmemName(), totalSize);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (channel != null) channel.close();
        server.close();
        deleteRecursively(tempDir);
    }

    /** TCP-only benchmark: 4 clients, mixed saves & loads. */
    @Test
    @Order(1)
    void benchmarkTcpOnly() throws Exception {
        for (int rows : FRAG_ROWS_TCP) {
            int dataSize = rows * ROW_SIZE;
            int numClients = 4;
            int opsPerClient = 20;

            // Pre-create some fragments
            try (TcpFragmentStore init = new TcpFragmentStore("127.0.0.1", tcpPort, 4, config)) {
                for (int i = 0; i < opsPerClient; i++) {
                    init.save(Fragment.uncompressed(new FragmentId("", "bench", "t", "tcp_pre", i),
                            makeData(dataSize, i)));
                }
            }

            ExecutorService exec = Executors.newFixedThreadPool(numClients * 2);
            List<Future<?>> futures = new ArrayList<>();
            long start = System.nanoTime();

            for (int c = 0; c < numClients; c++) {
                final int cid = c;
                futures.add(exec.submit(() -> {
                    try (TcpFragmentStore store = new TcpFragmentStore("127.0.0.1", tcpPort, 4, config)) {
                        for (int i = 0; i < opsPerClient; i++) {
                            store.save(Fragment.uncompressed(
                                    new FragmentId("", "bench", "t", "tcp_c" + cid, i),
                                    makeData(dataSize, cid * 1000 + i)));
                            store.load(new FragmentId("", "bench", "t", "tcp_pre", i % opsPerClient));
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) f.get(120, TimeUnit.SECONDS);
            long elapsed = System.nanoTime() - start;
            exec.shutdown();

            int totalSaves = numClients * opsPerClient;
            int totalLoads = numClients * opsPerClient;
            recordResult("TCP-only", rows, numClients, totalSaves, totalLoads, elapsed);
        }
    }

    /** Mixed benchmark: 2 TCP + 2 shmem clients. */
    @Test
    @Order(2)
    void benchmarkMixed() throws Exception {
        for (int rows : FRAG_ROWS_TCP) {
            int dataSize = rows * ROW_SIZE;
            int numTcp = 2, numShm = 2;
            int opsPerClient = 20;
            int slotsPerShmClient = 128 / (numShm + 4); // leave headroom

            ExecutorService exec = Executors.newFixedThreadPool(numTcp + numShm);
            List<Future<?>> futures = new ArrayList<>();
            long start = System.nanoTime();

            for (int c = 0; c < numTcp; c++) {
                final int cid = c;
                futures.add(exec.submit(() -> {
                    try (TcpFragmentStore store = new TcpFragmentStore("127.0.0.1", tcpPort, 4, config)) {
                        for (int i = 0; i < opsPerClient; i++) {
                            FragmentId id = new FragmentId("", "mix", "t", "tcp_" + cid, i);
                            store.save(Fragment.uncompressed(id, makeData(dataSize, cid * 1000 + i)));
                        }
                    }
                    return null;
                }));
            }
            for (int c = 0; c < numShm; c++) {
                final int cid = c;
                final int slotStart = cid * slotsPerShmClient;
                futures.add(exec.submit(() -> {
                    ShmemFragmentStore store = new ShmemFragmentStore(
                            channel, config, slotStart, slotsPerShmClient);
                    for (int i = 0; i < opsPerClient; i++) {
                        FragmentId id = new FragmentId("", "mix", "t", "shm_" + cid, i);
                        store.save(Fragment.uncompressed(id, makeData(dataSize, (cid + 10) * 1000 + i)));
                    }
                    return null;
                }));
            }

            for (Future<?> f : futures) f.get(120, TimeUnit.SECONDS);
            long elapsed = System.nanoTime() - start;
            exec.shutdown();

            int totalSaves = (numTcp + numShm) * opsPerClient;
            recordResult("Mixed", rows, numTcp + numShm, totalSaves, 0, elapsed);
        }
    }

    /** UDP-only benchmark: small fragments only. */
    @Test
    @Order(3)
    void benchmarkUdpOnly() throws Exception {
        for (int rows : FRAG_ROWS_SMALL) {
            int dataSize = rows * ROW_SIZE;
            int numOps = 50;

            UdpFragmentStore store = new UdpFragmentStore("127.0.0.1", udpPort, config);
            long start = System.nanoTime();
            for (int i = 0; i < numOps; i++) {
                FragmentId id = new FragmentId("", "udp", "t", "col", i);
                store.save(Fragment.uncompressed(id, makeData(dataSize, i)));
                store.load(id);
            }
            long elapsed = System.nanoTime() - start;
            store.close();

            recordResult("UDP-only", rows, 1, numOps, numOps, elapsed);
        }
    }

    @AfterAll
    static void printSummary() throws Exception {
        System.out.println("\n=== MULTI-CLIENT BENCHMARK RESULTS ===");
        System.out.printf("%-12s %-8s %-8s %-6s %-6s %-10s%n",
                "Mode", "Rows", "Clients", "Saves", "Loads", "Total(ms)");
        System.out.println("-".repeat(60));
        for (String l : resultLines) System.out.println(l);
        Path out = Path.of(System.getProperty("java.io.tmpdir"), "mdb_multi_benchmark.txt");
        Files.write(out, resultLines);
        System.out.println("Results written to: " + out);
    }

    static void recordResult(String mode, int rows, int clients, int saves, int loads, long nanos) {
        double ms = nanos / 1e6;
        String line = String.format("%-12s %-8d %-8d %-6d %-6d %-10.1f",
                mode, rows, clients, saves, loads, ms);
        resultLines.add(line);
        System.out.println("[BENCH] " + line);
    }

    static byte[] makeData(int size, int seed) {
        byte[] d = new byte[size];
        new Random(seed).nextBytes(d);
        return d;
    }

    void deleteRecursively(Path path) throws Exception {
        if (Files.exists(path)) {
            try (var walk = Files.walk(path)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(java.io.File::delete);
            }
        }
    }
}
