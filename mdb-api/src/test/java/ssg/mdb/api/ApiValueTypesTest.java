package ssg.mdb.api;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for simple value types in mdb-api: NoValue, Fragment, VacuumRequest,
 * VacuumResult, DropRequest, FragmentId validation.
 */
class ApiValueTypesTest {

    // ── NoValue ───────────────────────────────────────────────────────────────

    @Test
    void noValueIsSingleton() {
        assertThat(NoValue.INSTANCE).isSameAs(NoValue.INSTANCE);
        assertThat(NoValue.INSTANCE.toString()).isEqualTo("NO_VALUE");
    }

    // ── Fragment ──────────────────────────────────────────────────────────────

    @Test
    void fragmentUncompressedNotStructured() {
        FragmentId id = new FragmentId("", "ns", "tbl", "col", 0);
        Fragment f = Fragment.uncompressed(id, new byte[]{1, 2, 3});
        assertThat(f.isStructured()).isFalse();
        assertThat(f.meta()).isNull();
        assertThat(f.data()).containsExactly(1, 2, 3);
        assertThat(f.compressed()).isFalse();
    }

    @Test
    void fragmentStructuredHasMeta() {
        FragmentId id = new FragmentId("snap", "ns", "tbl", "col", 1);
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{0}, new byte[]{10}, 5L, 0L, 0L, 0L, 0L,
            StructuredFragmentMeta.FragmentState.NEW, 0L, null);
        Fragment f = Fragment.structured(id, new byte[]{42}, meta);
        assertThat(f.isStructured()).isTrue();
        assertThat(f.meta()).isSameAs(meta);
    }

    @Test
    void fragmentNullIdThrows() {
        assertThatThrownBy(() -> Fragment.uncompressed(null, new byte[0]))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fragmentNullDataThrows() {
        FragmentId id = new FragmentId("", "ns", "tbl", "col", 0);
        assertThatThrownBy(() -> Fragment.uncompressed(id, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    // ── FragmentId validation ─────────────────────────────────────────────────

    @Test
    void fragmentIdNullSnapshotThrows() {
        assertThatThrownBy(() -> new FragmentId(null, "ns", "tbl", "col", 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fragmentIdBlankNamespaceThrows() {
        assertThatThrownBy(() -> new FragmentId("", "  ", "tbl", "col", 0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fragmentIdNegativeIdThrows() {
        assertThatThrownBy(() -> new FragmentId("", "ns", "tbl", "col", -1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fragmentIdToPathLiveSnapshot() {
        FragmentId id = new FragmentId("", "ns", "tbl", "col", 3);
        assertThat(id.toPath()).isEqualTo("_live/ns/tbl/col/3.frag");
    }

    @Test
    void fragmentIdToPathNamedSnapshot() {
        FragmentId id = new FragmentId("snap1", "ns", "tbl", "col", 0);
        assertThat(id.toPath()).isEqualTo("snap1/ns/tbl/col/0.frag");
    }

    // ── VacuumRequest ─────────────────────────────────────────────────────────

    @Test
    void vacuumRequestTableFactory() {
        VacuumRequest req = VacuumRequest.table("snap", "ns", "t1");
        assertThat(req.scope()).isEqualTo(VacuumScope.TABLE);
        assertThat(req.tables()).containsExactly("t1");
        assertThat(req.namespace()).isEqualTo("ns");
        assertThat(req.snapshot()).isEqualTo("snap");
    }

    @Test
    void vacuumRequestTablesFactory() {
        VacuumRequest req = VacuumRequest.tables("snap", "ns", List.of("t1", "t2"));
        assertThat(req.scope()).isEqualTo(VacuumScope.TABLES);
        assertThat(req.tables()).containsExactlyInAnyOrder("t1", "t2");
    }

    @Test
    void vacuumRequestNamespaceFactory() {
        VacuumRequest req = VacuumRequest.namespace("snap", "ns");
        assertThat(req.scope()).isEqualTo(VacuumScope.NAMESPACE);
        assertThat(req.tables()).isNull();
    }

    @Test
    void vacuumRequestDbFactory() {
        VacuumRequest req = VacuumRequest.db("snap");
        assertThat(req.scope()).isEqualTo(VacuumScope.DB);
        assertThat(req.namespace()).isNull();
        assertThat(req.tables()).isNull();
    }

    // ── DropRequest ───────────────────────────────────────────────────────────

    @Test
    void dropRequestTruncate() {
        DropRequest req = DropRequest.truncate("snap", "ns", "tbl");
        assertThat(req.snapshot()).isEqualTo("snap");
        assertThat(req.namespace()).isEqualTo("ns");
        assertThat(req.table()).isEqualTo("tbl");
        assertThat(req.dropSchema()).isFalse();
    }

    @Test
    void dropRequestDropTable() {
        DropRequest req = DropRequest.dropTable("snap", "ns", "tbl");
        assertThat(req.dropSchema()).isTrue();
    }
}
