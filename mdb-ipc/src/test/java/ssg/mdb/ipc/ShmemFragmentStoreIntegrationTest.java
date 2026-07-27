package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.core.*;
import ssg.mdb.shmem.ShmemLayout;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * IPC integration tests. Requires C++ mdb-server.
 * Run with: -Dmdb.server.path=/path/to/mdb-server -Dmdb.integration=true
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
class ShmemFragmentStoreIntegrationTest {

    private static final String[] NAMESPACES = {"home", "work", "leisure"};
    private static final String[] TABLES = {"calendar", "contacts", "notes", "tasks", "settings"};
    private static final int ROWS_PER_FRAGMENT = 65535;
    private static final int ROW_SIZE = 4;

    private Path tempDir;
    private MdbConfig config;
    private ShmemServerProcess server;
    private ShmemChannel channel;
    private ShmemFragmentStore store;
    private DatabaseImpl db;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Files.createTempDirectory("mdb_ipc_test_");
        // shmemName is a full file path; the C++ server creates this file.
        String shmemPath = System.getProperty("java.io.tmpdir") + "/mdb_test_shmem_" + ProcessHandle.current().pid();
        config = new MdbConfig(ROWS_PER_FRAGMENT, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                IntegrationMode.SHARED_MEMORY_IPC, shmemPath,
                64L * 1024 * 1024, 16, tempDir.toString(), TransactionMode.NONE);
        server = new ShmemServerProcess(config);
        server.start();
        long totalSize = ShmemLayout.HEADER_SIZE + (long)config.commandSlots() * ShmemLayout.SLOT_SIZE + config.arenaSize();
        channel = new ShmemChannel(config.shmemName(), totalSize);
        store = new ShmemFragmentStore(channel, config);
        db = new DatabaseImpl(store, config);
    }

    @AfterEach
    void tearDown() throws Exception {
        store.close();
        server.close();
        deleteRecursively(tempDir);
    }

    @Test
    void testDbCreation() throws Exception {
        buildSchema();
        fillAllColumns();
        for (String ns : NAMESPACES) assertThat(db.namespaces()).contains(ns);
    }

    @Test
    void testSnapshotCreation() throws Exception {
        buildSchema();
        fillAllColumns();
        db.createSnapshot("snap1");
        assertThat(db.snapshots()).contains("snap1");
    }

    @Test
    void testDbScan() throws Exception {
        buildSchema();
        fillAllColumns();
        var scan = db.scanner().scan();
        assertThat(scan.namespaces()).hasSize(NAMESPACES.length);
    }

    @Test
    void testDbDeletion() throws Exception {
        buildSchema();
        fillAllColumns();
        db.dropDatabase();
        assertThat(db.namespaces()).isEmpty();
    }

    @Test
    void testCompressionRoundTrip() throws Exception {
        var id = new FragmentId("", "home", "calendar", "startDate", 0);
        byte[] data = new byte[ROWS_PER_FRAGMENT * ROW_SIZE];
        new Random(42).nextBytes(data);
        store.save(Fragment.uncompressed(id, data));
        Fragment loaded = store.load(id);
        assertThat(loaded).isNotNull();
        assertThat(loaded.data()).isEqualTo(data);
    }

    private void buildSchema() {
        Random rng = new Random(42);
        for (String ns : NAMESPACES) {
            db.createNamespace(ns);
            for (String table : TABLES) {
                db.createTable(ns, table);
                int cols = 5 + rng.nextInt(46);
                for (int c = 0; c < cols; c++) db.createColumn(ns, table, "col_" + c);
            }
        }
    }

    private void fillAllColumns() throws MdbException {
        for (String ns : NAMESPACES) {
            for (String table : TABLES) {
                for (String col : db.columns(ns, table)) {
                    byte[] data = new byte[ROWS_PER_FRAGMENT * ROW_SIZE];
                    new Random(col.hashCode()).nextBytes(data);
                    db.columnDataManager().writeColumn(ns, table, col, data, ROW_SIZE);
                }
            }
        }
    }

    private void deleteRecursively(Path path) throws IOException {
        if (Files.exists(path)) {
            try (var walk = Files.walk(path)) {
                walk.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(java.io.File::delete);
            }
        }
    }
}
