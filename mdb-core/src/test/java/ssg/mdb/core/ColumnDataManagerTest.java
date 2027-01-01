package ssg.mdb.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link ColumnDataManager} — fragment splitting on write and
 * reassembly on read, delegating persistence to the injected store.
 */
@DisplayName("ColumnDataManager")
class ColumnDataManagerTest {

    private static final class InMemoryStore implements FragmentStore {
        final Map<FragmentId, Fragment> store = new HashMap<>();
        @Override public void save(Fragment f) { store.put(f.id(), f); }
        @Override public Fragment load(FragmentId id) { return store.get(id); }
        @Override public void delete(FragmentId id) { store.remove(id); }
        @Override public boolean exists(FragmentId id) { return store.containsKey(id); }
        @Override public void close() {}
    }

    private InMemoryStore store;
    private FragmentRegistry registry;
    private ColumnDataManager cm;

    private static byte[] rows(int count, int rowSize) {
        byte[] data = new byte[count * rowSize];
        for (int r = 0; r < count; r++) data[r * rowSize] = (byte) r;
        return data;
    }

    @BeforeEach
    void setUp() {
        store = new InMemoryStore();
        registry = new FragmentRegistry();
        cm = new ColumnDataManager(store, registry, 2);
    }

    @Test
    @DisplayName("writeColumn splits into ceil(rows / rowsPerFragment) fragments")
    void writeSplitsIntoFragments() throws MdbException {
        // 5 rows x 4 bytes, 2 rows per fragment → 3 fragments (2 + 2 + 1 rows)
        cm.writeColumn("home", "calendar", "startDate", rows(5, 4), 4);

        assertThat(store.store).hasSize(3);
        assertThat(registry.fragmentIndices("", "home", "calendar", "startDate"))
                .containsExactly(0L, 1L, 2L);
        assertThat(store.store.get(new FragmentId("", "home", "calendar", "startDate", 0)).data())
                .hasSize(8);
        assertThat(store.store.get(new FragmentId("", "home", "calendar", "startDate", 1)).data())
                .hasSize(8);
        assertThat(store.store.get(new FragmentId("", "home", "calendar", "startDate", 2)).data())
                .hasSize(4); // partial tail fragment
    }

    @Test
    @DisplayName("writeColumn with an exact multiple produces no trailing fragment")
    void writeExactMultiple() throws MdbException {
        cm.writeColumn("home", "calendar", "startDate", rows(4, 4), 4);
        assertThat(store.store).hasSize(2);
    }

    @Test
    @DisplayName("write + read round-trips the full column; snapshot overloads work")
    void roundTrip() throws MdbException {
        cm.writeColumn("snap1", "home", "calendar", "startDate", rows(3, 4), 4);
        byte[] back = cm.readColumn("snap1", "home", "calendar", "startDate");
        assertThat(back).isEqualTo(rows(3, 4));

        cm.writeColumn("home", "calendar", "startDate", rows(2, 4), 4);
        assertThat(cm.readColumn("home", "calendar", "startDate")).isEqualTo(rows(2, 4));
    }

    @Test
    @DisplayName("readColumn skips fragments the store no longer has")
    void readSkipsMissingFragments() throws MdbException {
        cm.writeColumn("home", "calendar", "startDate", rows(4, 4), 4);
        store.store.remove(new FragmentId("", "home", "calendar", "startDate", 1));

        byte[] back = cm.readColumn("home", "calendar", "startDate");
        assertThat(back).hasSize(8); // only fragments 0 and 2 remain
    }

    @Test
    @DisplayName("readColumn of an unregistered column returns an empty array")
    void readEmpty() throws MdbException {
        assertThat(cm.readColumn("home", "calendar", "never")).isEmpty();
    }

    @Test
    @DisplayName("deleteColumn removes fragments from store and registry")
    void deleteColumn() throws MdbException {
        cm.writeColumn("snap1", "home", "calendar", "startDate", rows(3, 4), 4);
        cm.deleteColumn("snap1", "home", "calendar", "startDate");

        assertThat(store.store).isEmpty();
        assertThat(registry.fragmentIndices("snap1", "home", "calendar", "startDate")).isEmpty();
        assertThat(cm.readColumn("snap1", "home", "calendar", "startDate")).isEmpty();
    }
}
