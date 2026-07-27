package ssg.mdb.jni;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ssg.mdb.api.*;
import ssg.mdb.core.FragmentRegistry;
import ssg.mdb.tx.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * Transaction throughput benchmarks for CLIENT_SIDE and SERVER_SIDE modes.
 * Moved from mdb-tx to mdb-jni to avoid module cycle (mdb-jni -> mdb-tx -> mdb-jni).
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TransactionBenchmarkTest {

    enum LoadLevel {
        SMALL(10, 35), MEDIUM(50, 175), HIGH(100, 350);
        final int saves, loads;
        LoadLevel(int s, int l) { saves = s; loads = l; }
    }

    static final int[] FRAG_ROWS = {16384, 32768, 65535};
    static final int ROW_SIZE = 4;
    static final List<BenchResult> results = new CopyOnWriteArrayList<>();

    record BenchResult(String mode, LoadLevel level, int rows, int saves, int loads, long ms) {}

    private Path tempDir;
    private JniFragmentStore jniStore;
    private TransactionalFragmentStore store;
    private TransactionManagerImpl txManager;
    private FragmentRegistry registry;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_tx_bench_");
        MdbConfig config = MdbConfig.defaults(tempDir.toString());
        NativeLibraryLoader.load();
        jniStore = new JniFragmentStore(config);
        registry = new FragmentRegistry();
        txManager = new TransactionManagerImpl(jniStore, registry);
        store = new TransactionalFragmentStore(jniStore);
    }

    @AfterEach
    void tearDown() throws Exception {
        jniStore.close();
        deleteRecursively(tempDir);
    }

    static Stream<Object[]> args() {
        List<Object[]> cases = new ArrayList<>();
        for (LoadLevel l : LoadLevel.values())
            for (int r : FRAG_ROWS)
                cases.add(new Object[]{l, r});
        return cases.stream();
    }

    @ParameterizedTest(name = "noTx {0} rows={1}")
    @MethodSource("args")
    @Order(1)
    void benchmarkNoTx(LoadLevel level, int rows) throws Exception {
        int dataSize = rows * ROW_SIZE;
        byte[] data = makeData(dataSize, 42);
        int saves = level.saves, loads = level.loads;

        long start = System.nanoTime();
        for (int i = 0; i < saves; i++) {
            jniStore.save(Fragment.uncompressed(makeId("notx", level, rows, i), data));
        }
        for (int i = 0; i < loads; i++) {
            jniStore.load(makeId("notx", level, rows, i % saves));
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000;

        results.add(new BenchResult("NO-TX", level, rows, saves, loads, elapsed));
        System.out.printf("[TX-BENCH] NO-TX      %-8s rows=%-6d saves=%-4d loads=%-4d time=%dms%n",
            level, rows, saves, loads, elapsed);
    }

    @ParameterizedTest(name = "perOpTx {0} rows={1}")
    @MethodSource("args")
    @Order(2)
    void benchmarkPerOpTx(LoadLevel level, int rows) throws Exception {
        int dataSize = rows * ROW_SIZE;
        byte[] data = makeData(dataSize, 42);
        int saves = level.saves, loads = level.loads;

        long start = System.nanoTime();
        for (int i = 0; i < saves; i++) {
            Transaction tx = txManager.begin("");
            store.withTransaction(tx);
            store.save(Fragment.uncompressed(makeId("perop", level, rows, i), data));
            store.withTransaction(null);
            txManager.commit(tx, "");
        }
        for (int i = 0; i < loads; i++) {
            jniStore.load(makeId("perop", level, rows, i % saves));
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000;

        results.add(new BenchResult("PER-OP-TX", level, rows, saves, loads, elapsed));
        System.out.printf("[TX-BENCH] PER-OP-TX  %-8s rows=%-6d saves=%-4d loads=%-4d time=%dms%n",
            level, rows, saves, loads, elapsed);
    }

    @ParameterizedTest(name = "batchTx {0} rows={1}")
    @MethodSource("args")
    @Order(3)
    void benchmarkBatchTx(LoadLevel level, int rows) throws Exception {
        int dataSize = rows * ROW_SIZE;
        byte[] data = makeData(dataSize, 42);
        int saves = level.saves, loads = level.loads;

        long start = System.nanoTime();
        Transaction tx = txManager.begin("");
        store.withTransaction(tx);
        for (int i = 0; i < saves; i++) {
            store.save(Fragment.uncompressed(makeId("batch", level, rows, i), data));
        }
        store.withTransaction(null);
        txManager.commit(tx, "");

        for (int i = 0; i < loads; i++) {
            jniStore.load(makeId("batch", level, rows, i % saves));
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000;

        results.add(new BenchResult("BATCH-TX", level, rows, saves, loads, elapsed));
        System.out.printf("[TX-BENCH] BATCH-TX   %-8s rows=%-6d saves=%-4d loads=%-4d time=%dms%n",
            level, rows, saves, loads, elapsed);
    }

    @ParameterizedTest(name = "serverTx {0} rows={1}")
    @MethodSource("args")
    @Order(4)
    void benchmarkServerSideTx(LoadLevel level, int rows) throws Exception {
        int dataSize = rows * ROW_SIZE;
        byte[] data = makeData(dataSize, 42);
        int saves = level.saves, loads = level.loads;

        JniServerTransactionManager serverTxMgr = new JniServerTransactionManager(
                tempDir.toString());
        TransactionalFragmentStore routingStore = new TransactionalFragmentStore(jniStore);

        long start = System.nanoTime();
        for (int i = 0; i < saves; i++) {
            Transaction tx = serverTxMgr.begin("");
            routingStore.withTransaction(tx);
            routingStore.save(Fragment.uncompressed(makeId("srvtx", level, rows, i), data));
            routingStore.withTransaction(null);
            serverTxMgr.commit(tx, "");
        }
        for (int i = 0; i < loads; i++) {
            jniStore.load(makeId("srvtx", level, rows, i % saves));
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000;

        results.add(new BenchResult("SERVER-TX", level, rows, saves, loads, elapsed));
        System.out.printf("[TX-BENCH-SERVER] SERVER-TX  %-8s rows=%-6d saves=%-4d loads=%-4d time=%dms%n",
            level, rows, saves, loads, elapsed);
    }

    @AfterAll
    static void printSummary() throws Exception {
        System.out.println("\n=== TX BENCHMARK RESULTS ===");
        System.out.printf("%-12s %-8s %-8s %-6s %-6s %-10s%n",
            "Mode", "Level", "Rows", "Saves", "Loads", "Time(ms)");
        System.out.println("-".repeat(60));
        for (BenchResult r : results) {
            System.out.printf("[TX-BENCH] %-12s %-8s %-8d %-6d %-6d %-10d%n",
                r.mode(), r.level(), r.rows(), r.saves(), r.loads(), r.ms());
        }
        List<String> lines = new ArrayList<>();
        lines.add(String.format("%-12s %-8s %-8s %-6s %-6s %-10s",
            "Mode", "Level", "Rows", "Saves", "Loads", "Time(ms)"));
        for (BenchResult r : results) {
            lines.add(String.format("%-12s %-8s %-8d %-6d %-6d %-10d",
                r.mode(), r.level(), r.rows(), r.saves(), r.loads(), r.ms()));
        }
        Path out = Path.of(System.getProperty("java.io.tmpdir"), "mdb_tx_benchmark.txt");
        Files.write(out, lines);
        System.out.println("Results written to: " + out);
    }

    static FragmentId makeId(String prefix, LoadLevel level, int rows, int i) {
        return new FragmentId("", "bench", "tbl", prefix + "_" + level + "_" + rows + "_col" + i, 0);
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
