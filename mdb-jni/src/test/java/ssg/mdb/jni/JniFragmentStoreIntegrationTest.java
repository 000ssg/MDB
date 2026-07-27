package ssg.mdb.jni;

import ssg.mdb.api.*;
import ssg.mdb.core.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * JNI integration tests. Requires native library.
 * Run with: -Dmdb.native.path=/path/to/libmdb_jni.dylib -Dmdb.integration=true
 */
@EnabledIfSystemProperty(named = "mdb.integration", matches = "true")
class JniFragmentStoreIntegrationTest {

    private static final String[] NAMESPACES = {"home", "work", "leisure"};
    private static final String[] TABLES = {"calendar", "contacts", "notes", "tasks", "settings"};
    private static final int ROWS_PER_FRAGMENT = 65535;
    private static final int ROW_SIZE = 4;

    private Path tempDir;
    private MdbConfig config;
    private JniFragmentStore store;
    private DatabaseImpl db;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory("mdb_jni_test_");
        config = MdbConfig.defaults(tempDir.toString()).withRowsPerFragment(ROWS_PER_FRAGMENT);
        store = new JniFragmentStore(config);
        db = new DatabaseImpl(store, config);
    }

    @AfterEach
    void tearDown() throws Exception {
        store.close();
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
        assertThat(db.scanner().scan("snap1").namespaces()).hasSize(3);
    }

    @Test
    void testDbScan() throws Exception {
        buildSchema();
        fillAllColumns();
        var scan = db.scanner().scan();
        assertThat(scan.namespaces()).hasSize(NAMESPACES.length);
        for (var nsScan : scan.namespaces()) assertThat(nsScan.tables()).hasSize(TABLES.length);
    }

    @Test
    void testDbDeletion() throws Exception {
        buildSchema();
        fillAllColumns();
        db.dropDatabase();
        assertThat(db.namespaces()).isEmpty();
    }

    @Test
    void testCppCompressionRoundTrip() throws Exception {
        runCompressionRoundTrip(config.withCompressionMode(CompressionMode.SERVER_SIDE));
    }

    @Test
    void testJavaCompressionRoundTrip() throws Exception {
        runCompressionRoundTrip(config.withCompressionMode(CompressionMode.CLIENT_SIDE));
    }

    private void runCompressionRoundTrip(MdbConfig cfg) throws Exception {
        try (var s = new JniFragmentStore(cfg)) {
            var id = new FragmentId("", "home", "calendar", "startDate", 0);
            byte[] data = new byte[ROWS_PER_FRAGMENT * ROW_SIZE];
            new Random(42).nextBytes(data);
            s.save(Fragment.uncompressed(id, data));
            Fragment loaded = s.load(id);
            assertThat(loaded).isNotNull();
            assertThat(loaded.data()).isEqualTo(data);
        }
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
