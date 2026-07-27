package ssg.mdb.jni;

import jdk.jfr.Recording;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import ssg.mdb.api.*;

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
    private static Recording jfrRecording;

    @BeforeAll
    static void startJfr() throws Exception {
        jfrRecording = new Recording();
        jfrRecording.enable("ssg.mdb.*");
        jfrRecording.enable("jdk.GarbageCollection");
        jfrRecording.enable("jdk.ObjectAllocationInNewTLAB");
        jfrRecording.enable("jdk.ThreadSleep");
        jfrRecording.start();
    }

    private Path tempDir;
    private JniFragmentStore store;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_jni_bench_");
        MdbConfig config = MdbConfig.defaults(tempDir.toString());
        NativeLibraryLoader.load();
        store = new JniFragmentStore(config);
    }

    @AfterEach
    void tearDown() throws Exception {
        store.close();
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
        int preCreate = Math.min(loads, 200);

        // Pre-create fragments
        for (int i = 0; i < preCreate; i++) {
            store.save(Fragment.uncompressed(makeId(i), makeData(dataSize, i)));
        }

        int totalOps = saves + loads;
        ExecutorService exec = Executors.newFixedThreadPool(Math.min(totalOps, 64));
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

        recordResult("JNI", level, rows, saves, loads, elapsed);
    }

    @Test
    @Order(2)
    void testConcurrentReadWriteSameFragment() throws Exception {
        int rows = 65535;
        int dataSize = rows * ROW_SIZE;
        FragmentId id = makeId(0);
        int nWriters = 20, nReaders = 20;

        byte[] initial = makeData(dataSize, 0);
        store.save(Fragment.uncompressed(id, initial));

        byte[][] writtenData = new byte[nWriters][];
        for (int i = 0; i < nWriters; i++) writtenData[i] = makeData(dataSize, i + 1);

        ExecutorService exec = Executors.newFixedThreadPool(nWriters + nReaders);
        CyclicBarrier barrier = new CyclicBarrier(nWriters + nReaders);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < nWriters; i++) {
            final int wi = i;
            futures.add(exec.submit(() -> {
                barrier.await();
                for (int rep = 0; rep < 5; rep++) {
                    store.save(Fragment.uncompressed(id, writtenData[wi]));
                }
                return null;
            }));
        }
        for (int i = 0; i < nReaders; i++) {
            futures.add(exec.submit(() -> {
                barrier.await();
                for (int rep = 0; rep < 10; rep++) {
                    Fragment f = store.load(id);
                    if (f != null) {
                        byte[] d = f.data();
                        Assertions.assertEquals(dataSize, d.length,
                            "Loaded fragment has wrong size — indicates partial write corruption");
                    }
                }
                return null;
            }));
        }
        for (Future<?> f : futures) f.get(120, TimeUnit.SECONDS);
        exec.shutdown();

        Fragment finalFragment = store.load(id);
        Assertions.assertNotNull(finalFragment);
        Assertions.assertEquals(dataSize, finalFragment.data().length);
        boolean matchesKnown = false;
        for (byte[] w : writtenData) {
            if (Arrays.equals(finalFragment.data(), w)) { matchesKnown = true; break; }
        }
        if (!matchesKnown) matchesKnown = Arrays.equals(finalFragment.data(), initial);
        Assertions.assertTrue(matchesKnown,
            "Final fragment data does not match any known written payload — data corruption detected");
    }

    @AfterAll
    static void stopJfr() throws Exception {
        if (jfrRecording != null) {
            jfrRecording.stop();
            Path jfrFile = Path.of(System.getProperty("java.io.tmpdir"), "mdb_jni_benchmark.jfr");
            jfrRecording.dump(jfrFile);
            System.out.println("[JFR] Recording saved to: " + jfrFile);
            jfrRecording.close();
        }
        printSummary();
    }

    static void printSummary() throws Exception {
        System.out.println("\n=== JNI PERFORMANCE BENCHMARK RESULTS ===");
        System.out.printf("%-8s %-8s %-6s %-6s %-10s %-14s %-14s%n",
            "Level", "Rows", "Saves", "Loads", "Total(ms)", "Save tput/s", "Load tput/s");
        System.out.println("-".repeat(75));
        for (String l : resultLines) System.out.println(l);
        Path out = Path.of(System.getProperty("java.io.tmpdir"), "mdb_jni_benchmark.txt");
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
