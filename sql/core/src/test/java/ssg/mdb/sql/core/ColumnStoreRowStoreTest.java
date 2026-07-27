package ssg.mdb.sql.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;
import ssg.mdb.sql.api.RowScanResult;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;

@Tag("unit")
class ColumnStoreRowStoreTest {

    // ── Minimal in-memory FragmentStore ───────────────────────────────────────

    static class MapFragmentStore implements FragmentStore {
        private final ConcurrentHashMap<String, Fragment> map = new ConcurrentHashMap<>();

        private String key(FragmentId id) {
            return id.snapshot() + "/" + id.namespace() + "/" + id.table() + "/" + id.column() + "/" + id.fragmentId();
        }

        @Override public void save(Fragment f)                  { map.put(key(f.id()), f); }
        @Override public Fragment load(FragmentId id)           { return map.get(key(id)); }
        @Override public void delete(FragmentId id)             { map.remove(key(id)); }
        @Override public boolean exists(FragmentId id)          { return map.containsKey(key(id)); }
        @Override public void close()                           {}
        @Override public void drop(DropRequest req)             {
            map.keySet().removeIf(k -> k.startsWith(req.snapshot() + "/" + req.namespace() + "/" + req.table() + "/"));
        }
    }

    // ── Minimal in-memory TableDescriptorStore ────────────────────────────────

    static class MapDescriptorStore implements TableDescriptorStore {
        private final Map<String, TableDescriptor> map = new HashMap<>();

        private String key(String snap, String ns, String table) { return snap + "/" + ns + "/" + table; }

        @Override public TableDescriptor load(String snap, String ns, String table) { return map.get(key(snap, ns, table)); }
        @Override public void save(String snap, TableDescriptor td) { map.put(key(snap, td.namespace(), td.table()), td); }
    }

    // ── Test setup ─────────────────────────────────────────────────────────────

    private MapFragmentStore fragStore;
    private MapDescriptorStore descStore;
    private ColumnStoreRowStore rowStore;

    private static final String SNAP = "";
    private static final String NS   = "test";
    private static final String TBL  = "users";

    @BeforeEach
    void setUp() throws MdbException {
        fragStore = new MapFragmentStore();
        descStore = new MapDescriptorStore();
        rowStore  = new ColumnStoreRowStore(fragStore, descStore);

        TableDescriptor td = new TableDescriptor(NS, TBL, List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).unique(true).build(),
            ColumnDescriptor.builder("name", ColumnType.TEXT).build(),
            ColumnDescriptor.builder("score", ColumnType.DOUBLE).build()
        ));
        descStore.save(SNAP, td);
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    @Test
    void insertAndScanRows() throws MdbException {
        long r1 = rowStore.insertRow(SNAP, NS, TBL, new Object[]{1L, "Alice", 9.5});
        long r2 = rowStore.insertRow(SNAP, NS, TBL, new Object[]{2L, "Bob",   7.0});

        RowScanResult result = rowStore.scanRows(SNAP, NS, TBL);
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rowIds()).containsExactly(r1, r2);

        Object[] row0 = result.rows().get(0);
        assertThat(((Number) row0[0]).longValue()).isEqualTo(1L);
        assertThat(row0[1]).isEqualTo("Alice");
        assertThat(((Number) row0[2]).doubleValue()).isEqualTo(9.5);
    }

    @Test
    void readRowById() throws MdbException {
        long rowId = rowStore.insertRow(SNAP, NS, TBL, new Object[]{42L, "Charlie", 5.5});
        Object[] row = rowStore.readRow(SNAP, NS, TBL, rowId);

        assertThat(row).isNotNull();
        assertThat(((Number) row[0]).longValue()).isEqualTo(42L);
        assertThat(row[1]).isEqualTo("Charlie");
        assertThat(((Number) row[2]).doubleValue()).isEqualTo(5.5);
    }

    @Test
    void updateRow() throws MdbException {
        long rowId = rowStore.insertRow(SNAP, NS, TBL, new Object[]{99L, "Dana", 3.0});
        rowStore.updateRow(SNAP, NS, TBL, rowId, new Object[]{99L, "Dana Updated", 8.8});

        Object[] row = rowStore.readRow(SNAP, NS, TBL, rowId);
        assertThat(row[1]).isEqualTo("Dana Updated");
        assertThat(((Number) row[2]).doubleValue()).isEqualTo(8.8);
    }

    @Test
    void deleteRow() throws MdbException {
        long r1 = rowStore.insertRow(SNAP, NS, TBL, new Object[]{1L, "Eve",   6.0});
        long r2 = rowStore.insertRow(SNAP, NS, TBL, new Object[]{2L, "Frank", 7.0});

        rowStore.deleteRow(SNAP, NS, TBL, r1);

        RowScanResult result = rowStore.scanRows(SNAP, NS, TBL);
        assertThat(result.rows()).hasSize(1);
        assertThat(((Number) result.rows().get(0)[0]).longValue()).isEqualTo(2L);
    }

    @Test
    void decimalRoundTrip() throws MdbException {
        TableDescriptor td = new TableDescriptor(NS, "prices", List.of(
            ColumnDescriptor.builder("amount", ColumnType.DECIMAL).precision(10).scale(2).build()
        ));
        descStore.save(SNAP, td);

        BigDecimal val = new BigDecimal("12345.67");
        long rowId = rowStore.insertRow(SNAP, NS, "prices", new Object[]{val});

        Object[] row = rowStore.readRow(SNAP, NS, "prices", rowId);
        assertThat(row).isNotNull();
        assertThat(((BigDecimal) row[0])).isEqualByComparingTo(val);
    }

    @Test
    void multipleRowsRetainOrder() throws MdbException {
        for (int i = 0; i < 5; i++) {
            rowStore.insertRow(SNAP, NS, TBL, new Object[]{ (long) i, "User" + i, (double) i });
        }
        RowScanResult result = rowStore.scanRows(SNAP, NS, TBL);
        assertThat(result.rows()).hasSize(5);
        for (int i = 0; i < 5; i++) {
            assertThat(((Number) result.rows().get(i)[0]).longValue()).isEqualTo(i);
        }
    }

    @Test
    void readNonExistentRowReturnsNullValues() throws MdbException {
        Object[] row = rowStore.readRow(SNAP, NS, TBL, 0xDEADBEEFL);
        // Should return null or array of nulls — not throw
        // (row may be null if fragment doesn't exist)
        // Just assert it doesn't throw
    }
}
