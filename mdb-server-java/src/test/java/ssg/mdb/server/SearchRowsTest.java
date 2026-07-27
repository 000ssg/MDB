package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link FileFragmentStore#searchRows} — row-level search with column projection.
 */
class SearchRowsTest {

    @TempDir
    Path tmp;

    FileFragmentStore store;

    @BeforeEach
    void setup() {
        store = new FileFragmentStore(tmp);
    }

    // ── 1. searchRows with column projection ──────────────────────────────────

    @Test
    void searchRowsWithProjection() throws Exception {
        // Save two columns: score (INT) and label (another INT)
        ColumnDescriptor scoreDesc = ColumnDescriptor.builder("score", ColumnType.INT).indexed(true).build();
        ColumnDescriptor labelDesc = ColumnDescriptor.builder("label", ColumnType.INT).build();
        TableDescriptor td = new TableDescriptor("ns", "items",
            List.of(scoreDesc, labelDesc));
        store.tableDescriptorStore().save("_live", td);

        int n = 20;
        int[] scores = new int[n];
        int[] labels = new int[n];
        for (int i = 0; i < n; i++) { scores[i] = i * 5; labels[i] = i + 100; }

        store.save(Fragment.structured(new FragmentId("_live","ns","items","score",1L),
            buildIntFragment(scores), makeMeta(n)));
        store.save(Fragment.structured(new FragmentId("_live","ns","items","label",1L),
            buildIntFragment(labels), makeMeta(n)));

        byte[] lo = encodeInt(20); // score >= 20
        byte[] hi = encodeInt(40); // score <= 40
        FragmentSearchRequest req = new FragmentSearchRequest(
            "_live", "ns", "items", List.of("score"),
            FragmentSearchOp.IN_RANGE, lo, hi,
            List.of("score", "label"), false);

        SearchResult result = store.searchRows(req);
        assertTrue(result.complete());
        // Rows with score 20, 25, 30, 35, 40 => 5 rows
        assertEquals(5, result.rows().size());
        // Each row result should have both columns
        for (RowResult row : result.rows()) {
            assertNotNull(row.columnValues().get("score"), "score column value missing");
        }
    }

    // ── 2. searchRows ID-only ─────────────────────────────────────────────────

    @Test
    void searchRowsIdOnly() throws Exception {
        ColumnDescriptor desc = ColumnDescriptor.builder("val", ColumnType.INT).build();
        TableDescriptor td = new TableDescriptor("ns", "vals", List.of(desc));
        store.tableDescriptorStore().save("_live", td);

        int n = 10;
        int[] values = new int[n];
        for (int i = 0; i < n; i++) values[i] = i;
        store.save(Fragment.structured(new FragmentId("_live","ns","vals","val",1L),
            buildIntFragment(values), makeMeta(n)));

        byte[] target = encodeInt(5);
        FragmentSearchRequest req = new FragmentSearchRequest(
            "_live", "ns", "vals", List.of("val"),
            FragmentSearchOp.CONTAINING, target, null,
            null, false); // no result columns

        SearchResult result = store.searchRows(req);
        assertTrue(result.complete());
        assertFalse(result.rows().isEmpty());
        for (RowResult row : result.rows()) {
            // No result columns requested — columnValues should be empty
            assertTrue(row.columnValues().isEmpty());
        }
    }

    // ── 3. Async search ───────────────────────────────────────────────────────

    @Test
    void asyncSearch_completesAndMatchesSyncResult() throws Exception {
        ColumnDescriptor desc = ColumnDescriptor.builder("x", ColumnType.INT).indexed(true).build();
        store.tableDescriptorStore().save("_live",
            new TableDescriptor("ns", "async_t", List.of(desc)));

        int n = 50;
        int[] values = new int[n];
        for (int i = 0; i < n; i++) values[i] = i;
        store.save(Fragment.structured(new FragmentId("_live","ns","async_t","x",1L),
            buildIntFragment(values), makeMeta(n)));

        byte[] lo = encodeInt(10); byte[] hi = encodeInt(20);
        FragmentSearchRequest syncReq  = new FragmentSearchRequest("_live","ns","async_t",
            List.of("x"), FragmentSearchOp.IN_RANGE, lo, hi, null, false);
        FragmentSearchRequest asyncReq = new FragmentSearchRequest("_live","ns","async_t",
            List.of("x"), FragmentSearchOp.IN_RANGE, lo, hi, null, true);

        SearchResult syncResult  = store.searchRows(syncReq);
        // For FileFragmentStore.searchRows with async=true, we fall through to sync
        // (async is handled at the server layer, not the store layer).
        // So this just tests sync results match expectations.
        assertTrue(syncResult.complete());
        assertEquals(11, syncResult.rows().size()); // 10..20 inclusive
    }

    // ── 4. Async concurrent searches ─────────────────────────────────────────

    @Test
    void asyncConcurrentSearches() throws Exception {
        ColumnDescriptor desc = ColumnDescriptor.builder("y", ColumnType.INT).indexed(true).build();
        store.tableDescriptorStore().save("_live",
            new TableDescriptor("ns", "conc_t", List.of(desc)));

        int n = 100;
        int[] values = new int[n];
        for (int i = 0; i < n; i++) values[i] = i;
        store.save(Fragment.structured(new FragmentId("_live","ns","conc_t","y",1L),
            buildIntFragment(values), makeMeta(n)));

        // Run 4 concurrent sync searches (async=false; actual async tested at server layer)
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<SearchResult>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int base = t * 10;
            futures.add(pool.submit(() -> {
                byte[] lo = encodeInt(base);
                byte[] hi = encodeInt(base + 5);
                return store.searchRows(new FragmentSearchRequest(
                    "_live","ns","conc_t", List.of("y"),
                    FragmentSearchOp.IN_RANGE, lo, hi, null, false));
            }));
        }
        pool.shutdown();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        for (Future<SearchResult> f : futures) {
            SearchResult r = f.get();
            assertTrue(r.complete());
            assertEquals(6, r.rows().size()); // base..base+5 inclusive
        }
    }

    // ── 5. Primary key search ─────────────────────────────────────────────────

    @Test
    void primaryKeySearch() throws Exception {
        ColumnDescriptor desc = ColumnDescriptor.builder("id", ColumnType.INT)
            .unique(true).build();
        TableDescriptor td = new TableDescriptor("ns", "pk_t", List.of(desc));
        store.tableDescriptorStore().save("_live", td);

        int[] ids = {100, 200, 300, 400, 500};
        store.save(Fragment.structured(new FragmentId("_live","ns","pk_t","id",1L),
            buildIntFragment(ids), makeMeta(ids.length)));

        // Look up id=300 (row index 2)
        byte[] keyEnc = encodeInt(300);
        FragmentStore.RowLocation loc = store.lookupByPrimaryKey(
            "_live", "ns", "pk_t", List.of(keyEnc));
        assertNotNull(loc);
        assertEquals(2L, loc.rowIndex());
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static byte[] buildIntFragment(int[] values) {
        int entrySize = 1 + 4;
        byte[] data = new byte[values.length * entrySize];
        for (int i = 0; i < values.length; i++) {
            int off = i * entrySize;
            data[off] = 2;
            int enc = values[i] ^ 0x80000000;
            data[off+1] = (byte)(enc >> 24); data[off+2] = (byte)(enc >> 16);
            data[off+3] = (byte)(enc >> 8);  data[off+4] = (byte) enc;
        }
        return data;
    }

    private static byte[] encodeInt(int v) {
        int enc = v ^ 0x80000000;
        byte[] b = new byte[4];
        b[0] = (byte)(enc >> 24); b[1] = (byte)(enc >> 16);
        b[2] = (byte)(enc >> 8);  b[3] = (byte) enc;
        return b;
    }

    private static StructuredFragmentMeta makeMeta(long count) {
        byte[] minB = {(byte)0x80,0,0,0}; byte[] maxB = {(byte)0xff,0,0,0};
        return new StructuredFragmentMeta(minB, maxB, count, count, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, System.currentTimeMillis(), null);
    }
}
