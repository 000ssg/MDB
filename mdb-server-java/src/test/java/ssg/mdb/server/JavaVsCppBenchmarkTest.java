package ssg.mdb.server;

import jdk.jfr.Recording;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.cache.CachingFragmentStore;
import ssg.mdb.ipc.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * JFR-backed benchmark comparing C++ server, Java server, and JNI with/without caching.
 *
 * <p>Run with: {@code mvn test -pl mdb-server-java -Dmdb.integration=true
 *     -Dmdb.server.path=.../native/build/mdb-server}
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
class JavaVsCppBenchmarkTest {

    static final int SAVES = 100;
    static final int LOADS = 350;
    static final int ROWS = 65535;
    static final int SLOTS = 16;
    static final long ARENA = 256L * 1024 * 1024;

    enum Scenario {
        BASELINE_JAVA_NO_CACHE,
        JAVA_WITH_CACHE,
        JAVA_WITH_PACKING,
        BASELINE_CPP_NO_CACHE,
        CPP_WITH_CLIENT_CACHE
    }

    @Test
    void runAllScenarios(@TempDir Path tmp) throws Exception {
        List<String> results = new ArrayList<>();

        // Java server scenarios
        for (Scenario scenario : new Scenario[]{
            Scenario.BASELINE_JAVA_NO_CACHE,
            Scenario.JAVA_WITH_CACHE,
            Scenario.JAVA_WITH_PACKING
        }) {
            results.add(runJavaScenario(scenario, tmp));
        }

        // C++ server scenarios (requires mdb.server.path)
        String serverPath = System.getProperty("mdb.server.path");
        if (serverPath != null && Files.exists(Path.of(serverPath))) {
            for (Scenario scenario : new Scenario[]{
                Scenario.BASELINE_CPP_NO_CACHE,
                Scenario.CPP_WITH_CLIENT_CACHE
            }) {
                results.add(runCppScenario(scenario, tmp, serverPath));
            }
        }

        System.out.println("\n=== Benchmark Results ===");
        results.forEach(System.out::println);
    }

    private String runJavaScenario(Scenario scenario, Path tmp) throws Exception {
        Path base = tmp.resolve(scenario.name().toLowerCase());
        Files.createDirectories(base);
        Path shmemPath = tmp.resolve("shmem_" + scenario.name());

        CacheConfig cacheCfg = switch (scenario) {
            case BASELINE_JAVA_NO_CACHE -> CacheConfig.disabled();
            case JAVA_WITH_CACHE -> CacheConfig.defaults();
            case JAVA_WITH_PACKING -> CacheConfig.defaults().withPackingEnabled(true).withPackMinFragments(4);
            default -> CacheConfig.disabled();
        };

        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath.toString())
            .basePath(base.toString())
            .commandSlots(SLOTS)
            .arenaSize(ARENA)
            .rowsPerFragment(ROWS)
            .cacheConfig(cacheCfg)
            .build();

        try (JavaMdbServerThread st = new JavaMdbServerThread(server)) {
            st.start();
            long deadline = System.currentTimeMillis() + 5000;
            while (!Files.exists(shmemPath) && System.currentTimeMillis() < deadline) Thread.sleep(10);

            MdbConfig config = new MdbConfig(ROWS, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmemPath.toString(), ARENA, SLOTS,
                base.toString(), TransactionMode.NONE);

            try (ShmemChannel ch = new ShmemChannel(shmemPath.toString(), ARENA + ShmemLayout.totalHeaderSize(SLOTS))) {
                ShmemFragmentStore shmemStore = new ShmemFragmentStore(ch, config);
                return runBenchmark(scenario.name(), shmemStore);
            }
        }
    }

    private String runCppScenario(Scenario scenario, Path tmp, String serverPath) throws Exception {
        Path base = tmp.resolve(scenario.name().toLowerCase());
        Files.createDirectories(base);
        Path shmemPath = tmp.resolve("shmem_" + scenario.name());

        MdbConfig config = new MdbConfig(ROWS, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
            IntegrationMode.SHARED_MEMORY_IPC, shmemPath.toString(), ARENA, SLOTS,
            base.toString(), TransactionMode.NONE);

        try (ShmemServerProcess proc = new ShmemServerProcess(config)) {
            proc.start();
            try (ShmemChannel ch = new ShmemChannel(shmemPath.toString(), ARENA + ShmemLayout.totalHeaderSize(SLOTS))) {
                ShmemFragmentStore raw = new ShmemFragmentStore(ch, config);
                FragmentStore store = scenario == Scenario.CPP_WITH_CLIENT_CACHE
                    ? new CachingFragmentStore(raw, CacheConfig.defaults(), base)
                    : raw;
                return runBenchmark(scenario.name(), store);
            }
        }
    }

    private String runBenchmark(String scenarioName, FragmentStore store) throws Exception {
        Recording jfr = new Recording();
        jfr.enable("ssg.mdb.*");
        jfr.enable("jdk.GarbageCollection");
        jfr.enable("jdk.FileRead").withThreshold(Duration.ofMillis(1));
        jfr.enable("jdk.FileWrite").withThreshold(Duration.ofMillis(1));
        jfr.start();

        long start = System.currentTimeMillis();

        for (int i = 0; i < SAVES; i++) {
            FragmentId id = new FragmentId("", "bench", "tbl", "col", i);
            store.save(Fragment.uncompressed(id, ("bench_data_" + i).getBytes()));
        }
        for (int i = 0; i < LOADS; i++) {
            FragmentId id = new FragmentId("", "bench", "tbl", "col", i % SAVES);
            store.load(id);
        }
        if (store instanceof CachingFragmentStore cs) cs.flush();

        long elapsed = System.currentTimeMillis() - start;

        jfr.stop();
        Path jfrFile = Path.of(System.getProperty("java.io.tmpdir"), "mdb_" + scenarioName + ".jfr");
        jfr.dump(jfrFile);
        jfr.close();

        String result = String.format("[BENCH-SVR] %-40s saves=%d loads=%d rows=%d time=%dms jfr=%s",
            scenarioName, SAVES, LOADS, ROWS, elapsed, jfrFile);
        System.out.println(result);
        return result;
    }

    // ── Utility ──────────────────────────────────────────────────────────────

    /** Helper to compute the shmem file size. */
    static class ShmemLayout {
        static long totalHeaderSize(int slots) {
            return ssg.mdb.shmem.ShmemLayout.HEADER_SIZE
                + (long) slots * ssg.mdb.shmem.ShmemLayout.SLOT_SIZE;
        }
    }
}
