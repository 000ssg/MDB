package ssg.mdb.core;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class NamespaceRegistryTest {

    @Test
    void addAndQueryNamespace() {
        NamespaceRegistry reg = new NamespaceRegistry();
        reg.addNamespace("home");
        assertThat(reg.hasNamespace("home")).isTrue();
        assertThat(reg.namespaces()).contains("home");
    }

    @Test
    void unknownNamespaceReturnsFalse() {
        NamespaceRegistry reg = new NamespaceRegistry();
        assertThat(reg.hasNamespace("unknown")).isFalse();
    }

    @Test
    void addAndQueryTable() {
        NamespaceRegistry reg = new NamespaceRegistry();
        reg.addTable("work", "contacts");
        assertThat(reg.hasTable("work", "contacts")).isTrue();
        assertThat(reg.tables("work")).contains("contacts");
    }

    @Test
    void addAndQueryColumns() {
        NamespaceRegistry reg = new NamespaceRegistry();
        reg.addColumn("ns", "tbl", "colA");
        reg.addColumn("ns", "tbl", "colB");
        assertThat(reg.columns("ns", "tbl")).containsExactly("colA", "colB");
    }

    @Test
    void removeNamespace() {
        NamespaceRegistry reg = new NamespaceRegistry();
        reg.addNamespace("old");
        reg.removeNamespace("old");
        assertThat(reg.hasNamespace("old")).isFalse();
    }

    @Test
    void removeTable() {
        NamespaceRegistry reg = new NamespaceRegistry();
        reg.addTable("ns", "t1");
        reg.addTable("ns", "t2");
        reg.removeTable("ns", "t1");
        assertThat(reg.hasTable("ns", "t1")).isFalse();
        assertThat(reg.hasTable("ns", "t2")).isTrue();
    }

    @Test
    void unknownTableReturnsEmptyColumns() {
        NamespaceRegistry reg = new NamespaceRegistry();
        assertThat(reg.columns("ns", "missing")).isEmpty();
    }

    @Test
    void unknownNamespaceReturnsEmptyTables() {
        NamespaceRegistry reg = new NamespaceRegistry();
        assertThat(reg.tables("missing")).isEmpty();
    }

    @Test
    void idempotentAddNamespace() {
        NamespaceRegistry reg = new NamespaceRegistry();
        reg.addNamespace("ns");
        reg.addNamespace("ns"); // second call should not throw
        assertThat(reg.namespaces()).containsOnlyOnce("ns");
    }
}
