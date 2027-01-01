package ssg.mdb.core;

import ssg.mdb.api.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class DatabaseImplTest {

    private static final class InMemoryStore implements FragmentStore {
        final Map<FragmentId, Fragment> store = new HashMap<>();
        @Override public void save(Fragment f) { store.put(f.id(), f); }
        @Override public Fragment load(FragmentId id) { return store.get(id); }
        @Override public void delete(FragmentId id) { store.remove(id); }
        @Override public boolean exists(FragmentId id) { return store.containsKey(id); }
        @Override public void close() {}
    }

    private DatabaseImpl db;
    private InMemoryStore store;

    @BeforeEach
    void setUp() {
        store = new InMemoryStore();
        db = new DatabaseImpl(store, MdbConfig.defaults("/tmp").withRowsPerFragment(100));
    }

    @Test
    void testCreateStructure() {
        db.createNamespace("home");
        db.createTable("home", "calendar");
        db.createColumn("home", "calendar", "startDate");
        assertThat(db.namespaces()).contains("home");
        assertThat(db.tables("home")).contains("calendar");
        assertThat(db.columns("home", "calendar")).contains("startDate");
    }

    @Test
    void testWriteAndReadColumn() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        byte[] data = new byte[400];
        Arrays.fill(data, (byte) 42);
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        byte[] read = db.columnDataManager().readColumn("home", "calendar", "startDate");
        assertThat(read).isEqualTo(data);
    }

    @Test
    void testSnapshotCreation() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        byte[] data = new byte[200];
        Arrays.fill(data, (byte) 7);
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        db.createSnapshot("snap1");
        assertThat(db.snapshots()).contains("snap1");
        assertThat(db.fragmentCount("snap1", "home", "calendar", "startDate")).isGreaterThan(0);
    }

    @Test
    void testDropDatabase() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        byte[] data = new byte[200];
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        db.dropDatabase();
        assertThat(db.namespaces()).isEmpty();
        assertThat(store.store).isEmpty();
    }

    @Test
    void testDropSnapshotWithData() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        byte[] data = new byte[200];
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        db.createSnapshot("snap1");
        db.columnDataManager().writeColumn("snap1", "home", "calendar", "startDate", data, 100);

        db.dropSnapshot("snap1");

        assertThat(db.snapshots()).isEmpty();
        // only the live fragment remains
        assertThat(store.store).hasSize(1);
        assertThat(store.store.keySet().iterator().next().snapshot()).isEmpty();
    }

    @Test
    void testDropDatabaseWithSnapshot() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        byte[] data = new byte[200];
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        db.createSnapshot("snap1");
        db.columnDataManager().writeColumn("snap1", "home", "calendar", "startDate", data, 100);

        db.dropDatabase();

        assertThat(db.snapshots()).isEmpty();
        assertThat(db.namespaces()).isEmpty();
        assertThat(store.store).isEmpty();
    }

    @Test
    void testFragmentCountLiveAccessor() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        byte[] data = new byte[200];
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        assertThat(db.fragmentCount("home", "calendar", "startDate")).isEqualTo(1);
    }

    @Test
    void testDbScan() throws MdbException {
        db.createColumn("home", "calendar", "startDate");
        db.createColumn("work", "contacts", "email");
        byte[] data = new byte[200];
        db.columnDataManager().writeColumn("home", "calendar", "startDate", data, 100);
        db.columnDataManager().writeColumn("work", "contacts", "email", data, 100);
        var scan = db.scanner().scan();
        assertThat(scan.namespaces()).hasSize(2);
    }
}
