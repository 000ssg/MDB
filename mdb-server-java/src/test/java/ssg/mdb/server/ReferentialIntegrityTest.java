package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for referential integrity via DropRequest and cascadeDelete flag.
 */
class ReferentialIntegrityTest {

    @TempDir
    Path tmp;

    FileFragmentStore store;

    @BeforeEach
    void setup() {
        store = new FileFragmentStore(tmp);
    }

    // ── 1. Valid reference accepted ───────────────────────────────────────────

    @Test
    void dropNonReferencedTable_succeeds() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "standalone", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.save(Fragment.structured(new FragmentId("_live", "ns", "standalone", "id", 1L),
            buildLongFragment(new long[]{1L}), makeMeta(1)));

        // No other table references this one, so drop should succeed
        assertDoesNotThrow(() -> store.drop(DropRequest.dropTable("_live", "ns", "standalone")));
        assertFalse(store.exists(new FragmentId("_live", "ns", "standalone", "id", 1L)));
    }

    // ── 2. Invalid reference (non-cascade) rejected ───────────────────────────

    @Test
    void dropReferencedTable_withoutCascade_throwsException() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "ri_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        TableDescriptor b = new TableDescriptor("ns", "ri_b", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "ri_a").rowBits(20)
                .cascadeDelete(false).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.tableDescriptorStore().save("_live", b);

        ReferentialIntegrityException ex = assertThrows(ReferentialIntegrityException.class,
            () -> store.drop(DropRequest.dropTable("_live", "ns", "ri_a")));
        assertEquals("ri_a", ex.targetTable());
        assertTrue(ex.referringColumns().containsKey("ri_b"));
    }

    // ── 3. Drop with cascade deletes referring rows ───────────────────────────

    @Test
    void dropWithCascade_removesReferringFragments() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "cas_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        TableDescriptor b = new TableDescriptor("ns", "cas_b", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "cas_a").rowBits(20)
                .cascadeDelete(true).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.tableDescriptorStore().save("_live", b);

        store.save(Fragment.structured(new FragmentId("_live", "ns", "cas_a", "id", 1L),
            buildLongFragment(new long[]{1L}), makeMeta(1)));
        store.save(Fragment.structured(new FragmentId("_live", "ns", "cas_b", "a_ref", 1L),
            buildLongFragment(new long[]{1L << 20}), makeMeta(1)));

        assertDoesNotThrow(() -> store.drop(DropRequest.dropTable("_live", "ns", "cas_a")));

        assertFalse(store.exists(new FragmentId("_live", "ns", "cas_a", "id", 1L)));
        assertFalse(store.exists(new FragmentId("_live", "ns", "cas_b", "a_ref", 1L)));
    }

    // ── 4. Mixed cascade: some with, some without ─────────────────────────────

    @Test
    void dropMixed_partialCascade_throwsForNonCascade() throws Exception {
        TableDescriptor a = new TableDescriptor("ns", "mix_a", List.of(
            ColumnDescriptor.builder("id", ColumnType.LONG).build()
        ));
        // b references a with cascade
        TableDescriptor b = new TableDescriptor("ns", "mix_b", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "mix_a").rowBits(20)
                .cascadeDelete(true).build()
        ));
        // c references a WITHOUT cascade
        TableDescriptor c = new TableDescriptor("ns", "mix_c", List.of(
            ColumnDescriptor.builder("a_ref", ColumnType.REFERENCE)
                .referencedTable("ns", "mix_a").rowBits(20)
                .cascadeDelete(false).build()
        ));
        store.tableDescriptorStore().save("_live", a);
        store.tableDescriptorStore().save("_live", b);
        store.tableDescriptorStore().save("_live", c);

        // Drop a: b has cascade but c does not → should throw
        assertThrows(ReferentialIntegrityException.class,
            () -> store.drop(DropRequest.dropTable("_live", "ns", "mix_a")));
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
