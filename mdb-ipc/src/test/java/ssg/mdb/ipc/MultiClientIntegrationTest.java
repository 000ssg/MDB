package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.shmem.ShmemLayout;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Data integrity tests with multiple simulated clients accessing the same C++ server concurrently:
 * some via TCP, some via shmem (partitioned slots).
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
class MultiClientIntegrationTest {

    private static final int NUM_TCP_CLIENTS = 4;
    private static final int NUM_SHMEM_CLIENTS = 2;
    private static final int FRAGMENT_ROWS = 16384;
    private static final int FRAGMENTS_PER_CLIENT = 20;
    private static final int DATA_SIZE = FRAGMENT_ROWS * 4;
    private static final int TOTAL_SLOTS = 128;

    private Path tempDir;
    private MdbConfig config;
    private ShmemServerProcess server;
    private ShmemChannel channel;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_multi_test_");
        String shmemPath = System.getProperty("java.io.tmpdir")
                + "/mdb_multi_shmem_" + ProcessHandle.current().pid()
                + "_" + System.nanoTime();
        config = new MdbConfig(FRAGMENT_ROWS, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmemPath,
                256L * 1024 * 1024, TOTAL_SLOTS, tempDir.toString(), TransactionMode.NONE);
        server = new ShmemServerProcess(config).withTcpPort(0);
        server.start();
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

    @Test
    void testMixedClientsDataIntegrity() throws Exception {
        int tcpPort = server.getBoundTcpPort();
        assertTrue(tcpPort > 0, "TCP port must be bound");

        ConcurrentHashMap<String, byte[]> writtenData = new ConcurrentHashMap<>();
        ExecutorService exec = Executors.newFixedThreadPool(NUM_TCP_CLIENTS + NUM_SHMEM_CLIENTS);
        AtomicInteger errors = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        // TCP clients
        for (int c = 0; c < NUM_TCP_CLIENTS; c++) {
            final int clientId = c;
            futures.add(exec.submit(() -> {
                try (TcpFragmentStore store = new TcpFragmentStore("127.0.0.1", tcpPort, 4, config)) {
                    for (int f = 0; f < FRAGMENTS_PER_CLIENT; f++) {
                        FragmentId id = new FragmentId("", "multi", "table", "col_tcp_" + clientId, f);
                        byte[] data = makeData(DATA_SIZE, clientId * 1000 + f);
                        writtenData.put(id.toPath(), data);
                        store.save(Fragment.uncompressed(id, data));
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                    e.printStackTrace();
                }
                return null;
            }));
        }

        // Shmem clients — partitioned slot ranges
        int slotsPerClient = TOTAL_SLOTS / NUM_SHMEM_CLIENTS;
        for (int c = 0; c < NUM_SHMEM_CLIENTS; c++) {
            final int clientId = c;
            final int slotStart = clientId * slotsPerClient;
            futures.add(exec.submit(() -> {
                try {
                    ShmemFragmentStore store = new ShmemFragmentStore(
                            channel, config, slotStart, slotsPerClient);
                    for (int f = 0; f < FRAGMENTS_PER_CLIENT; f++) {
                        FragmentId id = new FragmentId("", "multi", "table", "col_shm_" + clientId, f);
                        byte[] data = makeData(DATA_SIZE, (clientId + 10) * 1000 + f);
                        writtenData.put(id.toPath(), data);
                        store.save(Fragment.uncompressed(id, data));
                    }
                } catch (Exception e) {
                    errors.incrementAndGet();
                    e.printStackTrace();
                }
                return null;
            }));
        }

        for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
        exec.shutdown();
        assertEquals(0, errors.get(), "No client should produce errors during write phase");

        // Cross-verification via TCP
        try (TcpFragmentStore verifyStore = new TcpFragmentStore("127.0.0.1", tcpPort, 8, config)) {
            for (Map.Entry<String, byte[]> entry : writtenData.entrySet()) {
                FragmentId id = parseId(entry.getKey());
                Fragment loaded = verifyStore.load(id);
                assertNotNull(loaded, "Fragment " + entry.getKey() + " not found");
                assertArrayEquals(entry.getValue(), loaded.data(),
                        "Data mismatch for fragment: " + entry.getKey());
            }
        }
    }

    @Test
    void testConcurrentWriteToSameFragmentMultiClient() throws Exception {
        int tcpPort = server.getBoundTcpPort();
        assertTrue(tcpPort > 0);

        FragmentId id = new FragmentId("", "conc", "table", "shared_col", 0);
        int nClients = 8;
        int writesPerClient = 10;

        // Prepare known data sets
        List<byte[]> knownPayloads = new ArrayList<>();
        for (int i = 0; i < nClients; i++) knownPayloads.add(makeData(DATA_SIZE, i));

        // Write initial
        try (TcpFragmentStore init = new TcpFragmentStore("127.0.0.1", tcpPort, 4, config)) {
            init.save(Fragment.uncompressed(id, knownPayloads.get(0)));
        }

        ExecutorService exec = Executors.newFixedThreadPool(nClients);
        List<Future<?>> futures = new ArrayList<>();
        for (int c = 0; c < nClients; c++) {
            final int ci = c;
            futures.add(exec.submit(() -> {
                try (TcpFragmentStore store = new TcpFragmentStore("127.0.0.1", tcpPort, 2, config)) {
                    for (int w = 0; w < writesPerClient; w++) {
                        store.save(Fragment.uncompressed(id, knownPayloads.get(ci)));
                    }
                }
                return null;
            }));
        }
        for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
        exec.shutdown();

        // Final state must be one of the known payloads — no corruption
        try (TcpFragmentStore verify = new TcpFragmentStore("127.0.0.1", tcpPort, 2, config)) {
            Fragment final_ = verify.load(id);
            assertNotNull(final_);
            assertEquals(DATA_SIZE, final_.data().length, "Data size must be intact — no corruption");
            boolean matchesKnown = knownPayloads.stream().anyMatch(kp -> Arrays.equals(kp, final_.data()));
            assertTrue(matchesKnown, "Final data must be one of the known written payloads");
        }
    }

    private static byte[] makeData(int size, int seed) {
        byte[] d = new byte[size];
        new Random(seed).nextBytes(d);
        return d;
    }

    /** Parse a FragmentId from a toPath() string: <snapshot>/<ns>/<table>/<col>/<id>.frag */
    private static FragmentId parseId(String path) {
        String[] parts = path.split("/");
        // path format from FragmentId.toPath():  snapshot/ns/table/col/id.frag
        String snapshot = parts[0].equals("_live") ? "" : parts[0];
        String idPart = parts[4].replace(".frag", "");
        return new FragmentId(snapshot, parts[1], parts[2], parts[3], Integer.parseInt(idPart));
    }

    private void deleteRecursively(Path path) throws Exception {
        if (Files.exists(path)) {
            try (var walk = Files.walk(path)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(java.io.File::delete);
            }
        }
    }
}
