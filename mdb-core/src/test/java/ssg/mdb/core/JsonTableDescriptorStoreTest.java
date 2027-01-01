package ssg.mdb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link JsonTableDescriptorStore} — the file-backed
 * {@link TableDescriptorStore} ({@code <base>/<snapshot>/<ns>/<table>/_schema.json}).
 */
@DisplayName("JsonTableDescriptorStore")
class JsonTableDescriptorStoreTest {

    @TempDir
    Path base;

    private static final String NS = "home";
    private static final String TBL = "calendar";

    private ColumnDescriptor fullText() {
        return ColumnDescriptor.builder("name", ColumnType.TEXT)
                .nullable(false).maxLength(10).pattern("[a-z]+")
                .indexed(true).unique(true).sqlTypeName("VARCHAR").rowBits(16)
                .defaultValue("x")
                .build();
    }

    private ColumnDescriptor fullDecimal() {
        return ColumnDescriptor.builder("amount", ColumnType.DECIMAL)
                .scale(2).precision(10).minValue(-1.5).maxValue(9.75)
                .compositeUnique(true).cascadeDelete(true)
                .build();
    }

    private ColumnDescriptor plainInt() {
        return ColumnDescriptor.builder("count", ColumnType.INT).build();
    }

    private ColumnDescriptor refColumn() {
        return ColumnDescriptor.builder("owner", ColumnType.REFERENCE)
                .referencedTable("people", "users").rowBits(32).build();
    }

    private ColumnDescriptor blobColumn() {
        return ColumnDescriptor.builder("payload", ColumnType.BYTE_ARRAY).maxBytes(64).build();
    }

    private TableDescriptor descriptor() {
        return new TableDescriptor(NS, TBL, List.of(
                fullText(), fullDecimal(), plainInt(), refColumn(), blobColumn()));
    }

    @Test
    @DisplayName("save + load round-trips every serialized column attribute")
    void roundTrip() throws MdbException {
        var store = new JsonTableDescriptorStore(base);
        store.save("s1", descriptor());

        TableDescriptor td = store.load("s1", NS, TBL);
        assertThat(td).isNotNull();
        assertThat(td.namespace()).isEqualTo(NS);
        assertThat(td.table()).isEqualTo(TBL);
        assertThat(td.columns()).hasSize(5);

        ColumnDescriptor name = td.column("name");
        assertThat(name.type()).isEqualTo(ColumnType.TEXT);
        assertThat(name.nullable()).isFalse();
        assertThat(name.maxLength()).isEqualTo(10);
        assertThat(name.pattern()).isEqualTo("[a-z]+");
        assertThat(name.indexed()).isTrue();
        assertThat(name.unique()).isTrue();
        assertThat(name.sqlTypeName()).isEqualTo("VARCHAR");
        assertThat(name.rowBits()).isEqualTo(16);
        assertThat(name.maxLength()).isNotNull();

        ColumnDescriptor amount = td.column("amount");
        assertThat(amount.type()).isEqualTo(ColumnType.DECIMAL);
        assertThat(amount.nullable()).isTrue(); // builder default
        assertThat(amount.scale()).isEqualTo(2);
        assertThat(amount.precision()).isEqualTo(10);
        assertThat(amount.minValue().doubleValue()).isEqualTo(-1.5);
        assertThat(amount.maxValue().doubleValue()).isEqualTo(9.75);
        assertThat(amount.compositeUnique()).isTrue();
        assertThat(amount.cascadeDelete()).isTrue();

        ColumnDescriptor count = td.column("count");
        assertThat(count.type()).isEqualTo(ColumnType.INT);
        assertThat(count.nullable()).isTrue();
        assertThat(count.maxLength()).isNull();
        assertThat(count.pattern()).isNull();
        assertThat(count.minValue()).isNull();
        assertThat(count.maxValue()).isNull();
        assertThat(count.maxBytes()).isNull();
        assertThat(count.indexed()).isFalse();
        assertThat(count.unique()).isFalse();
        assertThat(count.compositeUnique()).isFalse();
        assertThat(count.cascadeDelete()).isFalse();
        assertThat(count.scale()).isNull();
        assertThat(count.precision()).isNull();
        assertThat(count.sqlTypeName()).isNull();
        assertThat(count.rowBits()).isEqualTo(32); // builder default
        assertThat(count.referencedNamespace()).isNull();
        assertThat(count.referencedTable()).isNull();

        ColumnDescriptor owner = td.column("owner");
        assertThat(owner.type()).isEqualTo(ColumnType.REFERENCE);
        assertThat(owner.referencedNamespace()).isEqualTo("people");
        assertThat(owner.referencedTable()).isEqualTo("users");
        assertThat(owner.rowBits()).isEqualTo(32);

        ColumnDescriptor payload = td.column("payload");
        assertThat(payload.type()).isEqualTo(ColumnType.BYTE_ARRAY);
        assertThat(payload.maxBytes()).isEqualTo(64);
    }

    @Test
    @DisplayName("load of a missing table returns null")
    void loadMissing() throws MdbException {
        var store = new JsonTableDescriptorStore(base);
        assertThat(store.load("s1", "nope", "nope")).isNull();
    }

    @Test
    @DisplayName("a missing snapshot falls back to the _live schema; null/blank read _live directly")
    void snapshotFallback() throws MdbException {
        var store = new JsonTableDescriptorStore(base);
        store.save("", descriptor());

        assertThat(store.load("other-snap", NS, TBL)).isNotNull();
        assertThat(store.load(null, NS, TBL)).isNotNull();
        assertThat(store.load("   ", NS, TBL)).isNotNull();
    }

    @Test
    @DisplayName("save overwrites an existing schema file")
    void saveOverwrites() throws MdbException {
        var store = new JsonTableDescriptorStore(base);
        store.save("s1", descriptor());
        store.save("s1", new TableDescriptor(NS, TBL, List.of(plainInt())));

        TableDescriptor td = store.load("s1", NS, TBL);
        assertThat(td).isNotNull();
        assertThat(td.columns()).hasSize(1);
        assertThat(td.columns().get(0).name()).isEqualTo("count");
    }

    @Test
    @DisplayName("a corrupt schema file fails the load with MdbException")
    void corruptFileThrows() throws Exception {
        var store = new JsonTableDescriptorStore(base);
        Path file = base.resolve("_live").resolve(NS).resolve(TBL).resolve("_schema.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not json");

        assertThatThrownBy(() -> store.load(null, NS, TBL))
                .isInstanceOf(MdbException.class);
    }
}
