package ssg.mdb.ipc;

import ssg.mdb.api.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

/**
 * UDP integration tests. Requires C++ mdb-server.
 * Run with: -Dmdb.server.path=/path/to/mdb-server -Dmdb.integration=true
 *
 * Fragment size is limited to 4000 rows * 4 bytes = 16000 bytes, well under UDP 60KB limit.
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
class UdpFragmentStoreIntegrationTest {

    // Keep data size well under macOS UDP maxdgram (9216 bytes) minus the 512-byte header.
    // 2000 rows * 4 bytes = 8000 bytes data + 512 header = 8512 bytes < 9216 max.
    private static final int ROWS = 2000;
    private static final int ROW_SIZE = 4;
    private static final int DATA_SIZE = ROWS * ROW_SIZE;

    private Path tempDir;
    private MdbConfig config;
    private ShmemServerProcess server;
    private UdpFragmentStore store;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_udp_test_");
        String shmemPath = System.getProperty("java.io.tmpdir")
                + "/mdb_udp_shmem_" + ProcessHandle.current().pid()
                + "_" + System.nanoTime();
        config = new MdbConfig(ROWS, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmemPath, 64L * 1024 * 1024, 16, tempDir.toString(), TransactionMode.NONE);
        server = new ShmemServerProcess(config).withUdpPort(0);
        server.start();
        int udpPort = server.getBoundUdpPort();
        assertThat(udpPort).isGreaterThan(0);
        store = new UdpFragmentStore("127.0.0.1", udpPort, config);
    }

    @AfterEach
    void tearDown() throws Exception {
        store.close();
        server.close();
        deleteRecursively(tempDir);
    }

    @Test
    void testSaveLoadRoundTrip() throws Exception {
        var id = new FragmentId("", "ns", "tbl", "col", 0);
        byte[] data = makeData(DATA_SIZE, 42);
        store.save(Fragment.uncompressed(id, data));
        Fragment loaded = store.load(id);
        assertThat(loaded).isNotNull();
        assertThat(loaded.data()).isEqualTo(data);
    }

    @Test
    void testExists() throws Exception {
        var id = new FragmentId("", "ns", "tbl", "col", 1);
        assertThat(store.exists(id)).isFalse();
        store.save(Fragment.uncompressed(id, makeData(DATA_SIZE, 1)));
        assertThat(store.exists(id)).isTrue();
    }

    @Test
    void testDelete() throws Exception {
        var id = new FragmentId("", "ns", "tbl", "col", 2);
        store.save(Fragment.uncompressed(id, makeData(DATA_SIZE, 2)));
        assertThat(store.exists(id)).isTrue();
        store.delete(id);
        assertThat(store.exists(id)).isFalse();
    }

    private byte[] makeData(int size, int seed) {
        byte[] d = new byte[size];
        new Random(seed).nextBytes(d);
        return d;
    }

    private void deleteRecursively(Path path) throws Exception {
        if (Files.exists(path)) {
            try (var walk = Files.walk(path)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(java.io.File::delete);
            }
        }
    }
}
