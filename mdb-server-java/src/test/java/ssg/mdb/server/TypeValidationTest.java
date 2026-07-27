package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.core.*;
import ssg.mdb.core.TypeValidator;
import ssg.mdb.tx.PartialFragmentComposer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

/**
 * Type validation unit tests.
 * Tests the validation engine, table descriptor store, column encoder,
 * partial fragment composition, and reference encoding.
 */
class TypeValidationTest {

    @TempDir
    Path tmp;

    // ── Test 13: Schema JSON round-trip ───────────────────────────────────────

    @Test
    void schemaJsonRoundTrip() throws Exception {
        JsonTableDescriptorStore store = new JsonTableDescriptorStore(tmp);

        TableDescriptor td = new TableDescriptor("myNs", "myTable", List.of(
            ColumnDescriptor.builder("name", ColumnType.TEXT)
                .nullable(false).maxLength(100).build(),
            ColumnDescriptor.builder("age", ColumnType.INT)
                .minValue(0).maxValue(150).build(),
            ColumnDescriptor.builder("active", ColumnType.BOOLEAN)
                .nullable(true).build()
        ));

        store.save("_live", td);
        TableDescriptor loaded = store.load("_live", "myNs", "myTable");

        assertThat(loaded).isNotNull();
        assertThat(loaded.namespace()).isEqualTo("myNs");
        assertThat(loaded.table()).isEqualTo("myTable");
        assertThat(loaded.columns()).hasSize(3);
        assertThat(loaded.column("name").nullable()).isFalse();
        assertThat(loaded.column("name").maxLength()).isEqualTo(100);
        assertThat(loaded.column("age").minValue().doubleValue()).isEqualTo(0.0);
        assertThat(loaded.column("age").maxValue().doubleValue()).isEqualTo(150.0);
    }

    @Test
    void schemaJsonRoundTripWithReference() throws Exception {
        JsonTableDescriptorStore store = new JsonTableDescriptorStore(tmp);

        TableDescriptor td = new TableDescriptor("ns", "tbl", List.of(
            ColumnDescriptor.builder("ref", ColumnType.REFERENCE)
                .referencedTable("ns2", "other").rowBits(20).build()
        ));

        store.save("snap1", td);
        TableDescriptor loaded = store.load("snap1", "ns", "tbl");

        assertThat(loaded).isNotNull();
        ColumnDescriptor col = loaded.column("ref");
        assertThat(col.type()).isEqualTo(ColumnType.REFERENCE);
        assertThat(col.referencedNamespace()).isEqualTo("ns2");
        assertThat(col.referencedTable()).isEqualTo("other");
        assertThat(col.rowBits()).isEqualTo(20);
        assertThat(col.fragmentBits()).isEqualTo(43);
    }

    @Test
    void schemaFallsBackToLive() throws Exception {
        JsonTableDescriptorStore store = new JsonTableDescriptorStore(tmp);

        TableDescriptor td = new TableDescriptor("ns", "tbl", List.of(
            ColumnDescriptor.builder("val", ColumnType.INT).build()
        ));
        store.save("", td); // live snapshot

        // Loading from a non-existent snapshot should fall back to live
        TableDescriptor loaded = store.load("_tx_123", "ns", "tbl");
        assertThat(loaded).isNotNull();
        assertThat(loaded.column("val").type()).isEqualTo(ColumnType.INT);
    }

    // ── Test 15: Reference encoding/decoding ──────────────────────────────────

    @Test
    void referenceEncodingDecoding() {
        ColumnDescriptor desc = ColumnDescriptor.builder("ref", ColumnType.REFERENCE)
            .rowBits(32).build();

        long fragId = 5L;
        long rowIdx = 10L;

        long encoded = desc.encodeReference(fragId, rowIdx);
        assertThat(encoded).isGreaterThan(0);
        assertThat(desc.decodeFragmentId(encoded)).isEqualTo(fragId);
        assertThat(desc.decodeRowIndex(encoded)).isEqualTo(rowIdx);
        assertThat(desc.isValidReference(encoded)).isTrue();

        // Zero should be invalid
        assertThat(desc.isValidReference(0L)).isFalse();

        // Negative (MSB set) should be invalid
        assertThat(desc.isValidReference(Long.MIN_VALUE)).isFalse();
    }

    @Test
    void referenceEncodingWithCustomRowBits() {
        ColumnDescriptor desc = ColumnDescriptor.builder("ref", ColumnType.REFERENCE)
            .rowBits(20).build();

        assertThat(desc.fragmentBits()).isEqualTo(43);
        assertThat(desc.maxRowIndex()).isEqualTo((1L << 20) - 1);
        assertThat(desc.maxFragmentId()).isEqualTo((1L << 43) - 1);

        long encoded = desc.encodeReference(100L, 500L);
        assertThat(desc.decodeFragmentId(encoded)).isEqualTo(100L);
        assertThat(desc.decodeRowIndex(encoded)).isEqualTo(500L);
    }

    // ── Column value encoder tests ─────────────────────────────────────────────

    @Test
    void columnValueEncoderBoolean() {
        byte[] t = ColumnValueEncoder.encode(true, ColumnType.BOOLEAN);
        byte[] f = ColumnValueEncoder.encode(false, ColumnType.BOOLEAN);
        assertThat(t).isEqualTo(new byte[]{1});
        assertThat(f).isEqualTo(new byte[]{0});
        assertThat((Boolean) ColumnValueEncoder.decode(t, ColumnType.BOOLEAN)).isTrue();
        assertThat((Boolean) ColumnValueEncoder.decode(f, ColumnType.BOOLEAN)).isFalse();
        // Comparable: false < true
        assertThat(Arrays.compareUnsigned(f, t)).isLessThan(0);
    }

    @Test
    void columnValueEncoderInt() {
        byte[] neg = ColumnValueEncoder.encode(-1, ColumnType.INT);
        byte[] zero = ColumnValueEncoder.encode(0, ColumnType.INT);
        byte[] pos = ColumnValueEncoder.encode(1, ColumnType.INT);
        // Comparable order: -1 < 0 < 1
        assertThat(Arrays.compareUnsigned(neg, zero)).isLessThan(0);
        assertThat(Arrays.compareUnsigned(zero, pos)).isLessThan(0);
        assertThat(ColumnValueEncoder.decode(neg, ColumnType.INT)).isEqualTo(-1);
        assertThat(ColumnValueEncoder.decode(zero, ColumnType.INT)).isEqualTo(0);
        assertThat(ColumnValueEncoder.decode(pos, ColumnType.INT)).isEqualTo(1);
    }

    @Test
    void columnValueEncoderLong() {
        byte[] min = ColumnValueEncoder.encode(Long.MIN_VALUE, ColumnType.LONG);
        byte[] max = ColumnValueEncoder.encode(Long.MAX_VALUE, ColumnType.LONG);
        assertThat(Arrays.compareUnsigned(min, max)).isLessThan(0);
        assertThat(ColumnValueEncoder.decode(min, ColumnType.LONG)).isEqualTo(Long.MIN_VALUE);
        assertThat(ColumnValueEncoder.decode(max, ColumnType.LONG)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void columnValueEncoderDouble() {
        byte[] neg = ColumnValueEncoder.encode(-1.5, ColumnType.DOUBLE);
        byte[] zero = ColumnValueEncoder.encode(0.0, ColumnType.DOUBLE);
        byte[] pos = ColumnValueEncoder.encode(1.5, ColumnType.DOUBLE);
        assertThat(Arrays.compareUnsigned(neg, zero)).isLessThan(0);
        assertThat(Arrays.compareUnsigned(zero, pos)).isLessThan(0);
        assertThat(ColumnValueEncoder.decode(neg, ColumnType.DOUBLE)).isEqualTo(-1.5);
        assertThat(ColumnValueEncoder.decode(pos, ColumnType.DOUBLE)).isEqualTo(1.5);
    }

    @Test
    void columnValueEncoderText() {
        byte[] enc = ColumnValueEncoder.encode("hello", ColumnType.TEXT);
        assertThat(ColumnValueEncoder.decode(enc, ColumnType.TEXT)).isEqualTo("hello");
    }

    // ── Type validator tests ───────────────────────────────────────────────────

    @Test
    void nullableViolation() {
        ColumnDescriptor desc = ColumnDescriptor.builder("name", ColumnType.INT)
            .nullable(false).build();

        // Build a fragment with a null value (flag=1), INT has 5 bytes per entry (flag + 4 value bytes)
        byte[] data = new byte[5]; // 1 entry: flag=NULL, 4 padding bytes
        data[0] = 1; // PRESENT_NULL

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 1, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        Fragment fragment = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "name", 0), data, meta);

        TypeValidator validator = new TypeValidator();
        List<TypeValidator.ValidationError> errors =
            validator.validateFragment(fragment, desc, null, false);
        assertThat(errors).isNotEmpty();
        assertThat(errors.get(0).message()).contains("null not allowed");
    }

    @Test
    void lengthViolation() {
        ColumnDescriptor desc = ColumnDescriptor.builder("name", ColumnType.TEXT)
            .maxLength(5).build();

        String longText = "hello world"; // 11 chars > 5
        byte[] textBytes = longText.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        // Build variable-size data for 1 row
        byte[] data = buildVariableData(List.of(textBytes));

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 1, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        Fragment fragment = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "name", 0), data, meta);

        TypeValidator validator = new TypeValidator();
        List<TypeValidator.ValidationError> errors =
            validator.validateFragment(fragment, desc, null, false);
        assertThat(errors).isNotEmpty();
        assertThat(errors.get(0).message()).contains("maxLength");
    }

    @Test
    void rangeViolation() {
        ColumnDescriptor desc = ColumnDescriptor.builder("age", ColumnType.INT)
            .minValue(0).build();

        // Encode -1 as INT
        byte[] enc = ColumnValueEncoder.encode(-1, ColumnType.INT);
        byte[] data = new byte[5]; // 1 entry: flag=HAS_VALUE, 4 bytes
        data[0] = 2; // PRESENT_HAS_VALUE
        System.arraycopy(enc, 0, data, 1, 4);

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 1, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        Fragment fragment = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "age", 0), data, meta);

        TypeValidator validator = new TypeValidator();
        List<TypeValidator.ValidationError> errors =
            validator.validateFragment(fragment, desc, null, false);
        assertThat(errors).isNotEmpty();
        assertThat(errors.get(0).message()).contains("minValue");
    }

    @Test
    void validValuePassesValidation() {
        ColumnDescriptor desc = ColumnDescriptor.builder("age", ColumnType.INT)
            .minValue(0).maxValue(100).nullable(false).build();

        byte[] enc = ColumnValueEncoder.encode(42, ColumnType.INT);
        byte[] data = new byte[5];
        data[0] = 2; // PRESENT_HAS_VALUE
        System.arraycopy(enc, 0, data, 1, 4);

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 1, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        Fragment fragment = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "age", 0), data, meta);

        TypeValidator validator = new TypeValidator();
        List<TypeValidator.ValidationError> errors =
            validator.validateFragment(fragment, desc, null, false);
        assertThat(errors).isEmpty();
    }

    @Test
    void fullReportMode_collectsAllErrors() {
        ColumnDescriptor desc = ColumnDescriptor.builder("age", ColumnType.INT)
            .minValue(0).maxValue(10).nullable(false).build();

        // 3 rows: row0=null (nullable violation), row1=-5 (range), row2=20 (range)
        byte[] row0 = new byte[]{1, 0, 0, 0, 0}; // null
        byte[] row1 = buildIntEntry(-5);
        byte[] row2 = buildIntEntry(20);
        byte[] data = concat(row0, row1, row2);

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 3, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        Fragment fragment = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "age", 0), data, meta);

        TypeValidator validator = new TypeValidator();
        List<TypeValidator.ValidationError> errors =
            validator.validateFragment(fragment, desc, null, false); // fullReport
        assertThat(errors).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    void failFastMode_stopsAtFirstError() {
        ColumnDescriptor desc = ColumnDescriptor.builder("age", ColumnType.INT)
            .nullable(false).build();

        // 2 null rows
        byte[] row0 = new byte[]{1, 0, 0, 0, 0};
        byte[] row1 = new byte[]{1, 0, 0, 0, 0};
        byte[] data = concat(row0, row1);

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 2, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        Fragment fragment = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "age", 0), data, meta);

        TypeValidator validator = new TypeValidator();
        // failFast=true: stops at first error
        List<TypeValidator.ValidationError> errors =
            validator.validateFragment(fragment, desc, null, true);
        assertThat(errors).hasSize(1);
    }

    // ── Partial fragment composition ───────────────────────────────────────────

    @Test
    void partialFragmentComposer_singleFragment() throws Exception {
        PartialFragmentComposer composer = new PartialFragmentComposer();
        ColumnDescriptor desc = ColumnDescriptor.builder("val", ColumnType.INT).build();

        // Use an in-memory store
        InMemoryFragmentStore store = new InMemoryFragmentStore();

        // Store base fragment with 3 rows
        byte[] row0 = buildIntEntry(10);
        byte[] row1 = buildIntEntry(20);
        byte[] row2 = buildIntEntry(30);
        byte[] baseData = concat(row0, row1, row2);

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            null, null, 3, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 1000L, null);
        Fragment base = Fragment.structured(
            new FragmentId("_tx", "ns", "tbl", "val", 5L), baseData, meta);
        store.save(base);

        Fragment result = composer.compose(store, 5L, "_tx", "ns", "tbl", "val", desc);
        assertThat(result).isNotNull();
        assertThat(result.isStructured()).isTrue();
    }

    @Test
    void referenceDescriptor_invalidReference() {
        ColumnDescriptor desc = ColumnDescriptor.builder("ref", ColumnType.REFERENCE)
            .rowBits(32).build();

        assertThat(desc.isValidReference(0L)).isFalse();
        assertThat(desc.isValidReference(-1L)).isFalse(); // MSB set
        assertThat(desc.isValidReference(Long.MIN_VALUE)).isFalse();

        long valid = desc.encodeReference(1L, 0L);
        assertThat(desc.isValidReference(valid)).isTrue();
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private byte[] buildIntEntry(int value) {
        byte[] enc = ColumnValueEncoder.encode(value, ColumnType.INT);
        byte[] entry = new byte[5];
        entry[0] = 2; // PRESENT_HAS_VALUE
        System.arraycopy(enc, 0, entry, 1, 4);
        return entry;
    }

    private byte[] buildVariableData(List<byte[]> values) {
        int n = values.size();
        // Build entries
        List<byte[]> entries = new ArrayList<>();
        for (byte[] v : values) {
            ByteBuffer eb = ByteBuffer.allocate(1 + 4 + v.length).order(ByteOrder.LITTLE_ENDIAN);
            eb.put((byte) 2); // PRESENT_HAS_VALUE
            eb.putInt(v.length);
            eb.put(v);
            entries.add(eb.array());
        }
        int[] offsets = new int[n];
        int off = 0;
        for (int i = 0; i < n; i++) { offsets[i] = off; off += entries.get(i).length; }
        ByteBuffer out = ByteBuffer.allocate(4 + n * 4 + off).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(n);
        for (int o : offsets) out.putInt(o);
        for (byte[] e : entries) out.put(e);
        return out.array();
    }

    private byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] result = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, result, pos, a.length);
            pos += a.length;
        }
        return result;
    }

    // Simple in-memory FragmentStore for testing
    static class InMemoryFragmentStore implements FragmentStore {
        private final Map<String, Fragment> data = new ConcurrentHashMap<>();

        @Override public void save(Fragment fragment) { data.put(fragment.id().toPath(), fragment); }
        @Override public Fragment load(FragmentId id) { return data.get(id.toPath()); }
        @Override public void delete(FragmentId id) { data.remove(id.toPath()); }
        @Override public boolean exists(FragmentId id) { return data.containsKey(id.toPath()); }
        @Override public void close() {}
    }
}
