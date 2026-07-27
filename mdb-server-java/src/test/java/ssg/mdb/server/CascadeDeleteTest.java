package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for cascade delete behavior via DropRequest.
 */
class CascadeDeleteTest {

    @TempDir
    Path tmp;

    FileFragmentStore store;

    @BeforeEach
    void setup() {
        store = new FileFragmentStore(tmp);
    }

    // ── 1. Single-level cascade ───────────────────────────────────────────────

    @Test
    void singleLevelCascade_dropADeletesBFragments() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "sl_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        TableDescriptor b = new TableDescriptor("ns", "sl_b", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "sl_a").rowBits(20).cascadeDelete(true).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.tableDescriptorStore().save("_live", b);

        store.save(Fragment.structured(new FragmentId("_live", "ns", "sl_a", "id", 1L),
            buildLongFragment(new long[]{42L}), makeMeta(1)));
        store.save(Fragment.structured(new FragmentId("_live", "ns", "sl_b", "a_ref", 1L),
            buildLongFragment(new long[]{1L << 20}), makeMeta(1)));

        store.drop(DropRequest.dropTable("_live", "ns", "sl_a"));

        assertFalse(store.exists(new FragmentId("_live", "ns", "sl_a", "id", 1L)));
        assertFalse(store.exists(new FragmentId("_live", "ns", "sl_b", "a_ref", 1L)));
    }

    // ── 2. No cascade (strict reference) ─────────────────────────────────────

    @Test
    void noCascade_dropThrowsException() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "nc_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        TableDescriptor b = new TableDescriptor("ns", "nc_b", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "nc_a").rowBits(20).cascadeDelete(false).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.tableDescriptorStore().save("_live", b);

        store.save(Fragment.structured(new FragmentId("_live", "ns", "nc_a", "id", 1L),
            buildLongFragment(new long[]{1L}), makeMeta(1)));

        assertThrows(ReferentialIntegrityException.class,
            () -> store.drop(DropRequest.dropTable("_live", "ns", "nc_a")));

        // a's data should still be intact
        assertTrue(store.exists(new FragmentId("_live", "ns", "nc_a", "id", 1L)));
    }

    // ── 3. Drop unreferenced table succeeds ───────────────────────────────────

    @Test
    void dropUnreferencedTable_noException() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "un_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.save(Fragment.structured(new FragmentId("_live", "ns", "un_a", "id", 1L),
            buildLongFragment(new long[]{1L}), makeMeta(1)));

        assertDoesNotThrow(() -> store.drop(DropRequest.dropTable("_live", "ns", "un_a")));
        assertFalse(store.exists(new FragmentId("_live", "ns", "un_a", "id", 1L)));
    }

    // ── 4. Cascade delete + vacuum ────────────────────────────────────────────

    @Test
    void cascadeDeleteThenVacuum_compactionWorks() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "cv_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        TableDescriptor b = new TableDescriptor("ns", "cv_b", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "cv_a").rowBits(20).cascadeDelete(true).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.tableDescriptorStore().save("_live", b);

        // Write with gaps
        for (long fid : new long[]{1, 3, 5}) {
            store.save(Fragment.structured(new FragmentId("_live", "ns", "cv_a", "id", fid),
                buildLongFragment(new long[]{fid}), makeMeta(1)));
        }

        // Drop table a (which will also delete b's fragments due to cascade)
        store.drop(DropRequest.dropTable("_live", "ns", "cv_a"));

        // Now vacuum b (which should handle no fragments gracefully)
        VacuumResult result = store.vacuum(VacuumRequest.table("_live", "ns", "cv_b"));
        assertNotNull(result);
        assertEquals(1, result.tablesProcessed());
    }

    // ── 5. Truncate leaves schema intact ─────────────────────────────────────

    @Test
    void truncate_dataGoneSchemaRemains() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "trunc", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        store.tableDescriptorStore().save("_live", a);

        for (int i = 1; i <= 3; i++) {
            store.save(Fragment.structured(new FragmentId("_live", "ns", "trunc", "id", (long)i),
                buildLongFragment(new long[]{i}), makeMeta(1)));
        }

        store.drop(DropRequest.truncate("_live", "ns", "trunc"));

        // Data gone
        for (int i = 1; i <= 3; i++) {
            assertFalse(store.exists(new FragmentId("_live", "ns", "trunc", "id", (long)i)));
        }

        // Schema remains
        TableDescriptor loaded = store.tableDescriptorStore().load("_live", "ns", "trunc");
        assertNotNull(loaded);
        assertEquals("trunc", loaded.table());
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static byte[] buildLongFragment(long[] values) {
        int entrySize = 1 + 8;
        byte[] data = new byte[values.length * entrySize];
        for (int i = 0; i < values.length; i++) {
            int off = i * entrySize;
            data[off] = 2;
            long enc = values[i] ^ Long.MIN_VALUE;
            for (int b = 0; b < 8; b++) data[off + 1 + b] = (byte)(enc >>> (56 - b * 8));
        }
        return data;
    }

    private static StructuredFragmentMeta makeMeta(long count) {
        byte[] min = {(byte)0x80, 0, 0, 0};
        byte[] max = {(byte)0xff, 0, 0, 0};
        return new StructuredFragmentMeta(min, max, count, count, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, System.currentTimeMillis(), null);
    }
}
