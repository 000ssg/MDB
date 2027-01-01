package ssg.mdb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link TypeValidator} — fragment-row validation against
 * {@link ColumnDescriptor} constraints, both the fixed-size and variable-size
 * row layouts, and the REFERENCE integrity check.
 */
@DisplayName("TypeValidator")
class TypeValidatorTest {

    private final TypeValidator validator = new TypeValidator();

    private static final String NS = "home";
    private static final String TBL = "calendar";
    private static final String COL = "startDate";

    // ── fixture helpers ───────────────────────────────────────────────────────

    private static FragmentId fragId() {
        return new FragmentId("", NS, TBL, COL, 0);
    }

    /** Structured meta with the given per-row flag nibbles (defaults: NO_VALUE). */
    private static StructuredFragmentMeta meta(int rows, int... rowFlags) {
        byte[] flags = new byte[(rows + 1) / 2];
        for (int i = 0; i < rowFlags.length; i++) {
            StructuredFragmentMeta.setRowFlag(flags, i, rowFlags[i]);
        }
        return new StructuredFragmentMeta(null, null, rows, rows, 0, 0, 0,
                StructuredFragmentMeta.FragmentState.NEW, 0L, flags, 0L);
    }

    /** Fixed-size layout: per row, one flag byte + fixedValueSize(type) value bytes. */
    private static Fragment fixedFrag(ColumnType type, Object[] rows) {
        int size = switch (type) {
            case BOOLEAN, BYTE -> 1;
            case CHAR -> 2;
            case INT -> 4;
            default -> 8;
        };
        var data = new java.io.ByteArrayOutputStream();
        for (Object row : rows) {
            data.write(row == null ? StructuredFragmentMeta.FLAG_NULL
                    : StructuredFragmentMeta.FLAG_HAS_VALUE);
            if (row != null) {
                byte[] enc = ColumnValueEncoder.encode(row, type);
                data.write(enc, 0, enc.length);
            } else {
                for (int i = 0; i < size; i++) data.write(0);
            }
        }
        return Fragment.structured(fragId(), data.toByteArray(), meta(rows.length));
    }

    private static Fragment rawFrag(byte[] data, int rows) {
        return Fragment.structured(fragId(), data, meta(rows));
    }

    /** Variable-size layout: LE count, LE offsets, then per row flag + (LE len + bytes). */
    private static byte[] variableData(ColumnType type, Object... rows) {
        var entries = new ArrayList<byte[]>();
        for (Object row : rows) {
            var e = new java.io.ByteArrayOutputStream();
            if (row == null) {
                e.write(StructuredFragmentMeta.FLAG_NULL);
            } else {
                e.write(StructuredFragmentMeta.FLAG_HAS_VALUE);
                byte[] val = (type == ColumnType.TEXT)
                        ? ((String) row).getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        : (byte[]) row;
                var len = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(val.length);
                e.write(len.array(), 0, 4);
                e.write(val, 0, val.length);
            }
            entries.add(e.toByteArray());
        }
        // offsets are relative to the entries area (the validator computes
        // absOff = (4 + n * 4) + offsets[i])
        var out = new java.io.ByteArrayOutputStream();
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(rows.length).array(), 0, 4);
        int off = 0;
        for (byte[] e : entries) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(off).array(), 0, 4);
            off += e.length;
        }
        for (byte[] e : entries) out.write(e, 0, e.length);
        return out.toByteArray();
    }

    private static ColumnDescriptor desc(ColumnType type) {
        return ColumnDescriptor.builder(COL, type).build();
    }

    // ── guard arms ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("null or unstructured fragment → empty error list")
    void guardArms() {
        var d = desc(ColumnType.INT);
        assertThat(validator.validateFragment(null, d, null)).isEmpty();
        assertThat(validator.validateFragment(Fragment.uncompressed(fragId(), new byte[0]), d, null)).isEmpty();
    }

    // ── fixed-size rows ───────────────────────────────────────────────────────

    @Test
    @DisplayName("fixed INT: valid rows pass, null flag in non-nullable column fails")
    void fixedIntBasics() {
        var d = ColumnDescriptor.builder(COL, ColumnType.INT).nullable(false).build();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.INT,
                new Object[]{1, 2, 3}), d, null)).isEmpty();

        var err = validator.validateFragment(fixedFrag(ColumnType.INT,
                new Object[]{1, null, 3}), d, null);
        assertThat(err).hasSize(1);
        assertThat(err.get(0).rowIndex()).isEqualTo(1);
        assertThat(err.get(0).message()).contains("null not allowed");

        // nullable column: the same fragment is fine
        var dNullable = ColumnDescriptor.builder(COL, ColumnType.INT).nullable(true).build();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.INT,
                new Object[]{1, null, 3}), dNullable, null)).isEmpty();
    }

    @Test
    @DisplayName("fixed INT: NO_VALUE flag rows are skipped")
    void fixedIntNoValueSkipped() {
        // row 0: flag 0 (NO_VALUE), row 1: value
        var data = new java.io.ByteArrayOutputStream();
        data.write(StructuredFragmentMeta.FLAG_NO_VALUE);
        data.write(new byte[4], 0, 4);
        data.write(StructuredFragmentMeta.FLAG_HAS_VALUE);
        byte[] enc = ColumnValueEncoder.encode(7, ColumnType.INT);
        data.write(enc, 0, enc.length);
        var d = desc(ColumnType.INT);
        assertThat(validator.validateFragment(rawFrag(data.toByteArray(), 2), d, null)).isEmpty();
    }

    @Test
    @DisplayName("fail-fast stops at the first error; collect-all reports every one")
    void failFastVsCollectAll() {
        var d = ColumnDescriptor.builder(COL, ColumnType.INT).nullable(false)
                .minValue(0).build();
        var frag = fixedFrag(ColumnType.INT, new Object[]{-1, -2, 5});

        var fast = validator.validateFragment(frag, d, null, true);
        assertThat(fast).hasSize(1);
        assertThat(fast.get(0).rowIndex()).isEqualTo(0);

        var all = validator.validateFragment(frag, d, null, false);
        assertThat(all).extracting(TypeValidator.ValidationError::rowIndex)
                .containsExactly(0L, 1L);
    }

    @Test
    @DisplayName("fixed LONG/DOUBLE/BYTE: min and max bound arms")
    void numericBoundArms() {
        var longD = ColumnDescriptor.builder(COL, ColumnType.LONG).nullable(false)
                .minValue(-10L).maxValue(10L).build();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.LONG,
                new Object[]{-10L, 0L, 10L}), longD, null)).isEmpty();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.LONG,
                new Object[]{-11L}), longD, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("below minValue"));
        assertThat(validator.validateFragment(fixedFrag(ColumnType.LONG,
                new Object[]{11L}), longD, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("above maxValue"));

        var doubleD = ColumnDescriptor.builder(COL, ColumnType.DOUBLE).nullable(false)
                .minValue(1.0).maxValue(2.0).build();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.DOUBLE,
                new Object[]{1.5}), doubleD, null)).isEmpty();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.DOUBLE,
                new Object[]{0.5}), doubleD, null)).hasSize(1);

        // BYTE rides the same numeric arm with its 1-byte fixed size
        var byteD = ColumnDescriptor.builder(COL, ColumnType.BYTE).nullable(false)
                .minValue((byte) 0).maxValue((byte) 5).build();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.BYTE,
                new Object[]{(byte) 6}), byteD, null)).hasSize(1);
    }

    @Test
    @DisplayName("BOOLEAN/CHAR: no additional value checks (default arm), sizes 1/2")
    void booleanAndCharArms() {
        assertThat(validator.validateFragment(fixedFrag(ColumnType.BOOLEAN,
                new Object[]{true, false}), desc(ColumnType.BOOLEAN), null)).isEmpty();
        assertThat(validator.validateFragment(fixedFrag(ColumnType.CHAR,
                new Object[]{'A', 'z'}), desc(ColumnType.CHAR), null)).isEmpty();
    }

    @Test
    @DisplayName("base fragment present: both rowFlag arms taken, no errors")
    void baseFragmentArms() {
        // base row 0 = NO_VALUE (new-row arm), base row 1 = HAS_VALUE (else arm)
        var base = rawFrag(new byte[10], 2);
        StructuredFragmentMeta.setRowFlag(base.meta().rowFlags(), 1,
                StructuredFragmentMeta.FLAG_HAS_VALUE);
        var d = desc(ColumnType.INT);
        assertThat(validator.validateFragment(fixedFrag(ColumnType.INT,
                new Object[]{1, 2}), d, base)).isEmpty();
    }

    @Test
    @DisplayName("fixed REFERENCE: valid ref passes, invalid ref values fail")
    void fixedReferenceArms() {
        var d = ColumnDescriptor.builder(COL, ColumnType.REFERENCE)
                .nullable(false)
                .referencedTable(NS, TBL)
                .rowBits(32)
                .build();
        long validRef = d.encodeReference(1, 3);
        assertThat(validator.validateFragment(fixedFrag(ColumnType.REFERENCE,
                new Object[]{validRef}), d, null)).isEmpty();

        // 0 fails the ref > 0 check
        assertThat(validator.validateFragment(fixedFrag(ColumnType.REFERENCE,
                new Object[]{0L}), d, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("Invalid reference value"));
        // sign bit set → invalid
        assertThat(validator.validateFragment(fixedFrag(ColumnType.REFERENCE,
                new Object[]{Long.MIN_VALUE | 1L}), d, null)).hasSize(1);
    }

    // ── variable-size rows ────────────────────────────────────────────────────

    @Test
    @DisplayName("TEXT: valid, maxLength violation, pattern violation")
    void textArms() {
        var d = ColumnDescriptor.builder(COL, ColumnType.TEXT).nullable(false)
                .maxLength(4).pattern("[a-z]+").build();

        assertThat(validator.validateFragment(Fragment.structured(fragId(),
                variableData(ColumnType.TEXT, "abcd"), meta(1)), d, null)).isEmpty();

        assertThat(validator.validateFragment(Fragment.structured(fragId(),
                variableData(ColumnType.TEXT, "abcde"), meta(1)), d, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("exceeds maxLength"));

        assertThat(validator.validateFragment(Fragment.structured(fragId(),
                variableData(ColumnType.TEXT, "A1"), meta(1)), d, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("does not match pattern"));

        // null flag in a non-nullable TEXT column
        assertThat(validator.validateFragment(Fragment.structured(fragId(),
                variableData(ColumnType.TEXT, (Object) null), meta(1)), d, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("null not allowed"));
    }

    @Test
    @DisplayName("BYTE_ARRAY: maxBytes arm")
    void byteArrayArms() {
        var d = ColumnDescriptor.builder(COL, ColumnType.BYTE_ARRAY).nullable(false)
                .maxBytes(2).build();
        assertThat(validator.validateFragment(Fragment.structured(fragId(),
                variableData(ColumnType.BYTE_ARRAY, new byte[]{1, 2}), meta(1)), d, null))
                .isEmpty();
        assertThat(validator.validateFragment(Fragment.structured(fragId(),
                variableData(ColumnType.BYTE_ARRAY, new byte[]{1, 2, 3}), meta(1)), d, null))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("exceeds maxBytes"));
    }

    @Test
    @DisplayName("truncated / malformed variable layouts are handled defensively")
    void variableTruncatedArms() {
        var d = desc(ColumnType.TEXT);

        // data.length < 4
        assertThat(validator.validateFragment(rawFrag(new byte[]{1, 2}, 0), d, null)).isEmpty();
        // n < 0 (LE -1)
        assertThat(validator.validateFragment(rawFrag(
                new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF}, 0), d, null)).isEmpty();
        // offset table truncated: n=2 but only one offset present
        byte[] shortOffsets = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(2).putInt(12).array();
        assertThat(validator.validateFragment(rawFrag(shortOffsets, 2), d, null)).isEmpty();
        // offset points past the end
        byte[] pastEnd = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1).putInt(10_000).array();
        assertThat(validator.validateFragment(rawFrag(pastEnd, 1), d, null)).isEmpty();
        // entry has a flag byte but not the 4-byte length (absOff + 5 > data.length):
        // absOff = entriesBase(8) + offset(0) → flag sits at the last byte (8)
        byte[] lastByteFlag = new byte[]{1, 0, 0, 0, 0, (byte) 3};
        assertThat(validator.validateFragment(rawFrag(lastByteFlag, 1), d, null)).isEmpty();
        // negative length (13 bytes: n, offset, flag, len)
        byte[] negLen = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1).putInt(0).put((byte) 3).putInt(-1).array();
        assertThat(validator.validateFragment(rawFrag(negLen, 1), d, null)).isEmpty();
        // length larger than the remaining bytes
        byte[] longLen = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1).putInt(0).put((byte) 3).putInt(1_000_000).array();
        assertThat(validator.validateFragment(rawFrag(longLen, 1), d, null)).isEmpty();
    }

    // ── validateReferences ────────────────────────────────────────────────────

    private static ColumnDescriptor refDescriptor() {
        return ColumnDescriptor.builder(COL, ColumnType.REFERENCE)
                .referencedTable(NS, TBL).rowBits(32).build();
    }

    /** Reference layout: per row, one flag byte + 8-byte encoded reference. */
    private static Fragment refFrag(int[] flags, long... refs) {
        var data = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < flags.length; i++) {
            data.write(flags[i]);
            if (i < refs.length && flags[i] == StructuredFragmentMeta.FLAG_DEFAULT) {
                byte[] enc = ColumnValueEncoder.encode(refs[i], ColumnType.REFERENCE);
                data.write(enc, 0, enc.length);
            } else {
                for (int b = 0; b < 8; b++) data.write(0);
            }
        }
        return Fragment.structured(fragId(), data.toByteArray(), meta(flags.length));
    }

    @Test
    @DisplayName("validateReferences guard arms: null fragment, non-REFERENCE, missing target")
    void referenceGuardArms() throws MdbException {
        assertThat(validator.validateReferences(null, refDescriptor(), null, "")).isEmpty();
        assertThat(validator.validateReferences(refFrag(new int[]{2}, 1L),
                desc(ColumnType.INT), null, "")).isEmpty();
        var noTarget = ColumnDescriptor.builder(COL, ColumnType.REFERENCE).build();
        assertThat(validator.validateReferences(refFrag(new int[]{2}, 1L), noTarget, null, "")).isEmpty();
    }

    @Test
    @DisplayName("validateReferences: non-flag-2 rows skipped, invalid value, dangling ref")
    void referenceRowArms() throws MdbException {
        var d = refDescriptor();
        long validRef = d.encodeReference(7, 2);

        // flags 0, 1, 3 are skipped → no errors
        assertThat(validator.validateReferences(
                refFrag(new int[]{0, 1, 3}, 0, 0, 0), d, null, "")).isEmpty();

        // invalid reference value (0 fails isValidReference)
        assertThat(validator.validateReferences(refFrag(new int[]{2}, 0L), d, null, ""))
                .extracting(TypeValidator.ValidationError::message)
                .anyMatch(m -> m.contains("Invalid reference value"));

        // valid value → the (simplified) loader cannot resolve the fragment → dangling
        var dangling = validator.validateReferences(
                refFrag(new int[]{2}, validRef), d, null, "snap1");
        assertThat(dangling).hasSize(1);
        assertThat(dangling.get(0).message()).contains("Dangling reference");
        assertThat(dangling.get(0).message()).contains("snap1");
        // record → API report conversion
        var report = dangling.get(0).toReportError();
        assertThat(report.rowIndex()).isEqualTo(0L);
        assertThat(report.columnName()).isEqualTo(COL);
        assertThat(report.fragmentPath()).isEqualTo(fragId().toPath());
        assertThat(report.message()).contains("Dangling reference");
    }
}
