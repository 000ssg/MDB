package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for delta snapshot creation, chain resolution, deletion, and materialization.
 */
class DeltaSnapshotTest {

    @TempDir
    Path tmp;

    FileFragmentStore store;

    @BeforeEach
    void setup() {
        store = new FileFragmentStore(tmp);
    }

    // ── 1. Delta commit creates chain ─────────────────────────────────────────

    @Test
    void deltaCommitCreatesChain() throws Exception {
        // Save a fragment in _live (base)
        FragmentId baseId = new FragmentId("_live", "ns", "t", "col", 1L);
        store.save(Fragment.uncompressed(baseId, new byte[]{1, 2, 3}));

        // Create a tx snapshot with a modified fragment
        FragmentId txId = new FragmentId("_tx_abc_v0", "ns", "t", "col", 2L);
        store.save(Fragment.uncompressed(txId, new byte[]{4, 5, 6}));

        // Commit delta
        String deltaName = store.commitDelta("_tx_abc_v0", "_live");
        assertNotNull(deltaName);
        assertTrue(deltaName.startsWith("_delta_"));
        assertTrue(deltaName.contains("_of__live"));

        // Delta dir and meta file should exist
        Path deltaDir = tmp.resolve(deltaName);
        assertTrue(Files.exists(deltaDir), "Delta dir should exist: " + deltaDir);
        assertTrue(Files.exists(deltaDir.resolve("_delta_meta.json")),
            "_delta_meta.json should exist");

        // Load the delta meta
        DeltaSnapshotDescriptor meta = DeltaSnapshotDescriptor.load(
            deltaDir.resolve("_delta_meta.json"));
        assertEquals("_live", meta.baseSnapshot());
        assertTrue(meta.deletions().isEmpty());
    }

    // ── 2. Delta read walks chain ─────────────────────────────────────────────

    @Test
    void deltaReadWalksChain() throws Exception {
        // Save fragment 1 in _live
        FragmentId baseId = new FragmentId("_live", "ns", "t", "col", 1L);
        byte[] baseData = {10, 11, 12};
        store.save(Fragment.uncompressed(baseId, baseData));

        // Create tx with different fragment ID 2
        FragmentId txId = new FragmentId("_tx_delta1_v0", "ns", "t", "col", 2L);
        byte[] deltaData = {20, 21, 22};
        store.save(Fragment.uncompressed(txId, deltaData));

        // Commit delta
        String deltaName = store.commitDelta("_tx_delta1_v0", "_live");

        // Fragment 2 should be loadable from the delta snapshot
        FragmentId delta2 = new FragmentId(deltaName, "ns", "t", "col", 2L);
        Fragment loaded = store.load(delta2);
        assertNotNull(loaded);
        assertArrayEquals(deltaData, loaded.data());

        // Fragment 1 should fall back to _live
        FragmentId delta1 = new FragmentId(deltaName, "ns", "t", "col", 1L);
        Fragment fallback = store.load(delta1);
        assertNotNull(fallback);
        assertArrayEquals(baseData, fallback.data());
    }

    // ── 3. Delta deletion ─────────────────────────────────────────────────────

    @Test
    void deltaDeletion() throws Exception {
        // Save fragment in _live
        FragmentId baseId = new FragmentId("_live", "ns", "t", "col", 1L);
        store.save(Fragment.uncompressed(baseId, new byte[]{1, 2, 3}));

        // Create delta snapshot directory manually
        String deltaName = "_delta_testdel_of__live";
        Path deltaDir = tmp.resolve(deltaName);
        Files.createDirectories(deltaDir);
        DeltaSnapshotDescriptor meta = new DeltaSnapshotDescriptor("_live",
            System.currentTimeMillis(), Set.of());
        meta.save(deltaDir.resolve("_delta_meta.json"));

        // Delete the fragment from the delta snapshot
        FragmentId deltaId = new FragmentId(deltaName, "ns", "t", "col", 1L);
        store.delete(deltaId);

        // Load from delta — should return null (deleted)
        Fragment loaded = store.load(deltaId);
        assertNull(loaded, "Fragment deleted in delta should return null");

        // Verify deletion is recorded in meta
        DeltaSnapshotDescriptor updated = DeltaSnapshotDescriptor.load(
            deltaDir.resolve("_delta_meta.json"));
        assertFalse(updated.deletions().isEmpty());
    }

    // ── 4. Delta chain depth 3 ────────────────────────────────────────────────

    @Test
    void deltaChainDepth3() throws Exception {
        // Layer 0 (_live): fragment 1 = [1]
        FragmentId id1 = new FragmentId("_live", "ns", "t", "col", 1L);
        store.save(Fragment.uncompressed(id1, new byte[]{1}));

        // Layer 1 delta of _live: fragment 2 = [2]
        FragmentId tx1 = new FragmentId("_tx_d1_v0", "ns", "t", "col", 2L);
        store.save(Fragment.uncompressed(tx1, new byte[]{2}));
        String delta1 = store.commitDelta("_tx_d1_v0", "_live");

        // Layer 2 delta of delta1: fragment 3 = [3]
        FragmentId tx2 = new FragmentId("_tx_d2_v0", "ns", "t", "col", 3L);
        store.save(Fragment.uncompressed(tx2, new byte[]{3}));
        String delta2 = store.commitDelta("_tx_d2_v0", delta1);

        // From delta2: should resolve fragment 1 via full chain
        FragmentId idFromDelta2 = new FragmentId(delta2, "ns", "t", "col", 1L);
        Fragment resolved = store.load(idFromDelta2);
        assertNotNull(resolved);
        assertArrayEquals(new byte[]{1}, resolved.data());

        // Fragment 2 should resolve through delta1
        FragmentId id2FromDelta2 = new FragmentId(delta2, "ns", "t", "col", 2L);
        Fragment resolved2 = store.load(id2FromDelta2);
        assertNotNull(resolved2);
        assertArrayEquals(new byte[]{2}, resolved2.data());

        // Fragment 3 should be directly in delta2
        FragmentId id3FromDelta2 = new FragmentId(delta2, "ns", "t", "col", 3L);
        Fragment resolved3 = store.load(id3FromDelta2);
        assertNotNull(resolved3);
        assertArrayEquals(new byte[]{3}, resolved3.data());
    }

    // ── 5. Normal commit doesn't break delta chain ────────────────────────────

    @Test
    void normalCommitCoexistsWithDeltaChain() throws Exception {
        // Normal fragment in _live
        FragmentId liveId = new FragmentId("_live", "ns", "t", "col", 10L);
        store.save(Fragment.uncompressed(liveId, new byte[]{99}));

        // Delta snapshot
        FragmentId txId = new FragmentId("_tx_n1_v0", "ns", "t", "col", 11L);
        store.save(Fragment.uncompressed(txId, new byte[]{88}));
        String delta1 = store.commitDelta("_tx_n1_v0", "_live");

        // Normal commit adds fragment 12 to _live
        FragmentId normalId = new FragmentId("_live", "ns", "t", "col", 12L);
        store.save(Fragment.uncompressed(normalId, new byte[]{77}));

        // Delta still resolves correctly
        Fragment loaded10 = store.load(new FragmentId(delta1, "ns", "t", "col", 10L));
        assertNotNull(loaded10);
        assertArrayEquals(new byte[]{99}, loaded10.data());
    }

    // ── 6. Materialise delta chain ────────────────────────────────────────────

    @Test
    void materializeDeltaChain() throws Exception {
        // Build a 2-level delta chain
        FragmentId id1 = new FragmentId("_live", "ns", "t", "col", 1L);
        store.save(Fragment.uncompressed(id1, new byte[]{10}));
        FragmentId tx1 = new FragmentId("_tx_m1_v0", "ns", "t", "col", 2L);
        store.save(Fragment.uncompressed(tx1, new byte[]{20}));
        String delta1 = store.commitDelta("_tx_m1_v0", "_live");

        // Materialize into "materialized"
        store.materializeSnapshot(delta1, "materialized");

        // Both fragments should be loadable from "materialized" directly
        Fragment f1 = store.load(new FragmentId("materialized", "ns", "t", "col", 1L));
        assertNotNull(f1);
        assertArrayEquals(new byte[]{10}, f1.data());

        Fragment f2 = store.load(new FragmentId("materialized", "ns", "t", "col", 2L));
        assertNotNull(f2);
        assertArrayEquals(new byte[]{20}, f2.data());
    }

    // ── 7. Materialized snapshot includes schema ──────────────────────────────

    @Test
    void materializedIncludesSchema() throws Exception {
        // Save a schema in _live
        FileTableDescriptorStore tds = store.tableDescriptorStore();
        TableDescriptor td = new TableDescriptor("ns", "t",
            List.of(ColumnDescriptor.builder("col", ColumnType.INT).build()));
        tds.save("_live", td);

        // Create delta
        FragmentId tx1 = new FragmentId("_tx_s1_v0", "ns", "t", "col", 1L);
        store.save(Fragment.uncompressed(tx1, new byte[]{1}));
        String delta = store.commitDelta("_tx_s1_v0", "_live");

        // Materialize
        store.materializeSnapshot(delta, "mat2");

        // Schema should be present in materialized snapshot
        Path schemaFile = tmp.resolve("mat2").resolve("ns").resolve("t").resolve("_schema.json");
        assertTrue(Files.exists(schemaFile), "_schema.json should exist in materialized snapshot");
    }
}
