package ssg.mdb.ipc;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ssg.mdb.api.*;
import ssg.mdb.shmem.ShmemLayout;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PerformanceBenchmarkTest {

    enum LoadLevel {
        SMALL(10, 35), MEDIUM(50, 175), HIGH(100, 350);
        final int saves, loads;
        LoadLevel(int s, int l) { saves = s; loads = l; }
    }

    static final int[] FRAG_ROWS = {16384, 32768, 65535};
    static final int ROW_SIZE = 4;
    static final List<String> resultLines = new CopyOnWriteArrayList<>();

    private Path tempDir;
    private MdbConfig config;
    private ShmemServerProcess server;
    private ShmemChannel channel;
    private ShmemFragmentStore store;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_ipc_bench_");
        String shmemPath = System.getProperty("java.io.tmpdir")
            + "/mdb_bench_shmem_" + ProcessHandle.current().pid() + "_" + System.nanoTime();
        config = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmemPath,
                128L * 1024 * 1024,  // 128MB arena
                128,                  // 128 slots
                tempDir.toString(), TransactionMode.NONE);
        server = new ShmemServerProcess(config);
        server.start();
        long totalSize = ShmemLayout.HEADER_SIZE
            + (long) config.commandSlots() * ShmemLayout.SLOT_SIZE
            + config.arenaSize();
        channel = new ShmemChannel(config.shmemName(), totalSize);
        store = new ShmemFragmentStore(channel, config);
    }

    @AfterEach
    void tearDown() throws Exception {
        store.close();
        server.close();
        deleteRecursively(tempDir);
    }

    static Stream<Object[]> args() {
        List<Object[]> cases = new ArrayList<>();
        for (LoadLevel l : LoadLevel.values())
            for (int r : FRAG_ROWS)
                cases.add(new Object[]{l, r});
        return cases.stream();
    }

    @ParameterizedTest(name = "{0} rows={1}")
    @MethodSource("args")
    @Order(1)
    void benchmarkConcurrentOps(LoadLevel level, int rows) throws Exception {
        int dataSize = rows * ROW_SIZE;
        int saves = level.saves, loads = level.loads;
        int preCreate = Math.min(loads, 100);

        // Pre-create fragments sequentially
        for (int i = 0; i < preCreate; i++) {
            store.save(Fragment.uncompressed(makeId(i), makeData(dataSize, i)));
        }

        int totalOps = saves + loads;
        int poolSize = Math.min(128, totalOps);
        ExecutorService exec = Executors.newFixedThreadPool(poolSize);
        List<Future<?>> futures = new ArrayList<>();

        long start = System.nanoTime();
        for (int i = 0; i < saves; i++) {
            final int fi = preCreate + i;
            futures.add(exec.submit(() -> {
                store.save(Fragment.uncompressed(makeId(fi), makeData(dataSize, fi)));
                return null;
            }));
        }
        for (int i = 0; i < loads; i++) {
            final int fi = i % preCreate;
            futures.add(exec.submit(() -> {
                store.load(makeId(fi));
                return null;
            }));
        }
        for (Future<?> f : futures) f.get(120, TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - start;
        exec.shutdown();

        recordResult("IPC", level, rows, saves, loads, elapsed);
    }

    @AfterAll
    static void printSummary() throws Exception {
        System.out.println("\n=== IPC PERFORMANCE BENCHMARK RESULTS ===");
        System.out.printf("%-8s %-8s %-6s %-6s %-10s %-14s %-14s%n",
            "Level", "Rows", "Saves", "Loads", "Total(ms)", "Save tput/s", "Load tput/s");
        System.out.println("-".repeat(75));
        for (String l : resultLines) System.out.println(l);
        Path out = Path.of(System.getProperty("java.io.tmpdir"), "mdb_ipc_benchmark.txt");
        Files.write(out, resultLines);
        System.out.println("Results written to: " + out);
    }

    static void recordResult(String mode, LoadLevel level, int rows, int saves, int loads, long nanos) {
        double ms = nanos / 1e6;
        double saveTput = saves / (nanos / 1e9);
        double loadTput = loads / (nanos / 1e9);
        String line = String.format("%-8s %-8d %-6d %-6d %-10.1f %-14.1f %-14.1f",
            level, rows, saves, loads, ms, saveTput, loadTput);
        resultLines.add(line);
        System.out.println("[BENCH] " + line);
    }

    static FragmentId makeId(int i) {
        return new FragmentId("", "bench", "table", "col", i);
    }

    static byte[] makeData(int size, int seed) {
        byte[] d = new byte[size];
        new Random(seed).nextBytes(d);
        return d;
    }

    void deleteRecursively(Path path) throws Exception {
        if (Files.exists(path)) {
            try (var walk = Files.walk(path)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile)
                    .forEach(java.io.File::delete);
            }
        }
    }
}
