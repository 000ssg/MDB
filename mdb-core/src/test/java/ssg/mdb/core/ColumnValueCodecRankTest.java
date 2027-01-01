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
 * Tests for {@link ColumnValueCodec} rank-prefix support: rank computation,
 * fixed/variable fragment re-encoding with 2-byte LE rank prefixes, and the
 * indexed search built on top of the rank order.
 */
@DisplayName("ColumnValueCodec — rank prefixes")
class ColumnValueCodecRankTest {

    private static ColumnDescriptor intDesc() {
        return ColumnDescriptor.builder("v", ColumnType.INT).build();
    }

    private static ColumnDescriptor textDesc() {
        return ColumnDescriptor.builder("v", ColumnType.TEXT).build();
    }

    // ── computeRanks ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("computeRanks: ascending unsigned-encoded order, nulls last")
    void computeRanksInts() {
        var values = new ArrayList<Object>(java.util.Arrays.asList(3, 1, null, 2));
        int[] ranks = ColumnValueCodec.computeRanks(values, intDesc());
        // sorted: 1, 2, 3, null → ranks of [3, 1, null, 2] = [2, 0, 3, 1]
        assertThat(ranks).containsExactly(2, 0, 3, 1);
    }

    @Test
    @DisplayName("computeRanks: negative ints sort below positives (sign-biased encoding)")
    void computeRanksNegative() {
        int[] ranks = ColumnValueCodec.computeRanks(List.of(5, -5, 0), intDesc());
        // sorted: -5, 0, 5 → ranks of [5, -5, 0] = [2, 0, 1]
        assertThat(ranks).containsExactly(2, 0, 1);
    }

    @Test
    @DisplayName("computeRanks: strings by UTF-8 bytes; all-null list keeps stable ranks")
    void computeRanksTextAndNulls() {
        int[] ranks = ColumnValueCodec.computeRanks(List.of("banana", "apple"), textDesc());
        assertThat(ranks).containsExactly(1, 0);

        var allNull = new ArrayList<Object>();
        allNull.add(null);
        allNull.add(null);
        int[] nullRanks = ColumnValueCodec.computeRanks(allNull, intDesc());
        assertThat(nullRanks).containsExactly(0, 1);
    }

    // ── rank prefix round-trips ───────────────────────────────────────────────

    @Test
    @DisplayName("prependRank + decodeRank round-trip incl. boundary ranks")
    void rankPrefixRoundTrip() {
        byte[] val = ColumnValueEncoder.encode(42, ColumnType.INT);
        for (int rank : new int[]{0, 1, 255, 256, 65535}) {
            byte[] prefixed = ColumnValueCodec.prependRank(rank, val);
            assertThat(prefixed).hasSize(2 + val.length);
            assertThat(ColumnValueCodec.decodeRank(new ByteSlice(prefixed))).isEqualTo(rank);
            assertThat(java.util.Arrays.copyOfRange(prefixed, 2, prefixed.length))
                    .isEqualTo(val);
        }
        // empty value (null row)
        byte[] empty = ColumnValueCodec.prependRank(7, new byte[0]);
        assertThat(empty).hasSize(2);
        assertThat(ColumnValueCodec.decodeRank(new ByteSlice(empty))).isEqualTo(7);
    }

    @Test
    @DisplayName("decodeValueSkipRank decodes the value after the rank prefix")
    void decodeValueSkipRank() {
        byte[] enc = ColumnValueEncoder.encode(1234, ColumnType.INT);
        byte[] data = ColumnValueCodec.prependRank(9, enc);
        Object v = ColumnValueCodec.decodeValueSkipRank(new ByteSlice(data), intDesc());
        assertThat(((Number) v).intValue()).isEqualTo(1234);
    }

    // ── fixed-size re-encoding ────────────────────────────────────────────────

    /** Fixed layout: per row [flag][4-byte encoded INT]. */
    private static byte[] fixedIntData(Object... values) {
        var out = new java.io.ByteArrayOutputStream();
        for (Object v : values) {
            out.write(v == null ? ColumnValueCodec.FLAG_NULL
                    : ColumnValueCodec.FLAG_HAS_VALUE);
            if (v != null) {
                byte[] enc = ColumnValueEncoder.encode((Integer) v, ColumnType.INT);
                out.write(enc, 0, enc.length);
            } else {
                out.write(new byte[4], 0, 4);
            }
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("addRankPrefixesFixed + removeRankPrefixesFixed round-trip, flags preserved")
    void fixedRoundTrip() {
        byte[] in = fixedIntData(3, null, 1, 2);
        byte[] prefixed = ColumnValueCodec.addRankPrefixesFixed(in, intDesc());
        assertThat(prefixed).hasSize(4 * (1 + 2 + 4)); // flags preserved, +2 bytes per row

        // flags unchanged
        for (int i = 0; i < 4; i++) {
            assertThat(prefixed[i * 7]).isEqualTo(in[i * 5]);
        }

        // ranks: sorted values 1, 2, 3, null → rows [3, null, 1, 2] get [2, 3, 0, 1]
        int[] expected = {2, 3, 0, 1};
        for (int i = 0; i < 4; i++) {
            int rank = (prefixed[i * 7 + 1] & 0xFF) | ((prefixed[i * 7 + 2] & 0xFF) << 8);
            assertThat(rank).as("rank of row %d", i).isEqualTo(expected[i]);
        }

        // values intact after the rank prefix
        assertThat(java.util.Arrays.copyOfRange(prefixed, 2 * 7 + 3, 2 * 7 + 7))
                .isEqualTo(ColumnValueEncoder.encode(1, ColumnType.INT));

        // inverse restores the input byte-for-byte
        assertThat(ColumnValueCodec.removeRankPrefixesFixed(prefixed, intDesc())).isEqualTo(in);
    }

    // ── variable-size re-encoding ─────────────────────────────────────────────

    /** Variable layout: [n LE][n offsets LE, relative to the entries base][entries]. */
    private static byte[] variableTextData(String... values) {
        var entries = new ArrayList<byte[]>();
        for (String v : values) {
            var e = new java.io.ByteArrayOutputStream();
            if (v == null) {
                e.write(ColumnValueCodec.FLAG_NULL);
            } else {
                e.write(ColumnValueCodec.FLAG_HAS_VALUE);
                byte[] b = v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                var len = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(b.length);
                e.write(len.array(), 0, 4);
                e.write(b, 0, b.length);
            }
            entries.add(e.toByteArray());
        }
        var out = new java.io.ByteArrayOutputStream();
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(values.length).array(), 0, 4);
        int off = 0;
        for (byte[] e : entries) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(off).array(), 0, 4);
            off += e.length;
        }
        for (byte[] e : entries) out.write(e, 0, e.length);
        return out.toByteArray();
    }

    @Test
    @DisplayName("addRankPrefixesVariable: ranks inserted, null entry stays 3 bytes")
    void variableRankPrefixes() {
        byte[] in = variableTextData("banana", null, "apple");
        byte[] out = ColumnValueCodec.addRankPrefixesVariable(in, textDesc());

        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(buf.getInt()).isEqualTo(3);
        int base = 4 + 3 * 4;
        int[] offsets = {buf.getInt(), buf.getInt(), buf.getInt()};

        // ranks: sorted "apple", "banana", null → rows get [1, 2, 0]
        int[] expected = {1, 2, 0};
        for (int i = 0; i < 3; i++) {
            int abs = base + offsets[i];
            int rank = (out[abs + 1] & 0xFF) | ((out[abs + 2] & 0xFF) << 8);
            assertThat(rank).as("rank of row %d", i).isEqualTo(expected[i]);
        }

        // null entry: [flag][rank(2)] only
        int nullAbs = base + offsets[1];
        assertThat(out[nullAbs]).isEqualTo(ColumnValueCodec.FLAG_NULL);

        // value entry: [flag][rank(2)][len(4)][bytes]
        int appleAbs = base + offsets[2];
        int len = ByteBuffer.wrap(out, appleAbs + 3, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        assertThat(len).isEqualTo(5);
        assertThat(new String(out, appleAbs + 7, len, java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo("apple");
    }

    @Test
    @DisplayName("addRankPrefixesVariable guard arms: short / empty / truncated input")
    void variableGuardArms() {
        // data.length < 4 → returned as-is
        assertThat(ColumnValueCodec.addRankPrefixesVariable(new byte[]{1, 2}, textDesc()))
                .isEqualTo(new byte[]{1, 2});
        // n = 0 → returned as-is
        byte[] n0 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array();
        assertThat(ColumnValueCodec.addRankPrefixesVariable(n0, textDesc())).isEqualTo(n0);
        // n < 0 → returned as-is
        byte[] nNeg = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).array();
        assertThat(ColumnValueCodec.addRankPrefixesVariable(nNeg, textDesc())).isEqualTo(nNeg);

        // offset points past the end → treated as a null row
        byte[] pastEnd = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1).putInt(10_000).array();
        byte[] out1 = ColumnValueCodec.addRankPrefixesVariable(pastEnd, textDesc());
        ByteBuffer b1 = ByteBuffer.wrap(out1).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(b1.getInt()).isEqualTo(1);

        // entry has a flag byte but not the length (absOff + 5 > data.length) → null row:
        // 9 bytes, n=1, offset=0, flag at the last byte (8)
        byte[] lastByte = new byte[]{1, 0, 0, 0, 0, 0, 0, 0, (byte) ColumnValueCodec.FLAG_HAS_VALUE};
        byte[] out2 = ColumnValueCodec.addRankPrefixesVariable(lastByte, textDesc());
        ByteBuffer b2 = ByteBuffer.wrap(out2).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(b2.getInt()).isEqualTo(1);
        int abs = (4 + 4) + b2.getInt();
        assertThat(out2[abs]).isEqualTo(ColumnValueCodec.FLAG_HAS_VALUE);
    }

    // ── searchFixedIndexed ────────────────────────────────────────────────────

    @Test
    @DisplayName("searchFixedIndexed: every operator, null rows skipped")
    void searchOps() {
        byte[] data = ColumnValueCodec.addRankPrefixesFixed(fixedIntData(5, 10, 15, null), intDesc());
        var d = intDesc();
        byte[] v5 = ColumnValueEncoder.encode(5, ColumnType.INT);
        byte[] v10 = ColumnValueEncoder.encode(10, ColumnType.INT);
        byte[] v15 = ColumnValueEncoder.encode(15, ColumnType.INT);

        assertThat(ColumnValueCodec.searchFixedIndexed(data, d, v10, null, FragmentSearchOp.CONTAINING))
                .containsExactly(1);
        assertThat(ColumnValueCodec.searchFixedIndexed(data, d, v5, v15, FragmentSearchOp.IN_RANGE))
                .containsExactlyInAnyOrder(0, 1, 2);
        assertThat(ColumnValueCodec.searchFixedIndexed(data, d, v10, null, FragmentSearchOp.ABOVE_OR_EQUAL))
                .containsExactlyInAnyOrder(1, 2);
        assertThat(ColumnValueCodec.searchFixedIndexed(data, d, v10, null, FragmentSearchOp.ABOVE))
                .containsExactly(2);
        assertThat(ColumnValueCodec.searchFixedIndexed(data, d, v10, null, FragmentSearchOp.BELOW_OR_EQUAL))
                .containsExactlyInAnyOrder(0, 1);
        assertThat(ColumnValueCodec.searchFixedIndexed(data, d, v10, null, FragmentSearchOp.BELOW))
                .containsExactly(0);
    }

    @Test
    @DisplayName("fixedValueSize: one size per fixed type, 8-byte default")
    void fixedValueSizeArms() {
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.BOOLEAN)).isEqualTo(1);
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.BYTE)).isEqualTo(1);
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.CHAR)).isEqualTo(2);
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.INT)).isEqualTo(4);
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.LONG)).isEqualTo(8);
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.DOUBLE)).isEqualTo(8);
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.REFERENCE)).isEqualTo(8);
        // variable-size types ride the 8-byte default
        assertThat(ColumnValueCodec.fixedValueSize(ColumnType.TEXT)).isEqualTo(8);
    }

    @Test
    @DisplayName("searchFixedIndexed: empty data, and out-of-range rank entries are guarded")
    void searchEdgeCases() {
        var d = intDesc();
        assertThat(ColumnValueCodec.searchFixedIndexed(new byte[0], d,
                new byte[4], null, FragmentSearchOp.CONTAINING)).isEmpty();

        // two rows, but both rank bytes exceed n → sortedToRow stays 0 and row 0
        // is visited for every rank slot (guard arm: rank < n)
        byte[] enc5 = ColumnValueEncoder.encode(5, ColumnType.INT);
        byte[] enc10 = ColumnValueEncoder.encode(10, ColumnType.INT);
        byte[] data = new byte[2 * 7];
        data[0] = ColumnValueCodec.FLAG_HAS_VALUE;
        data[1] = 0x03; data[2] = 0x02; // rank 515 > n = 2
        System.arraycopy(enc5, 0, data, 3, 4);
        data[7] = ColumnValueCodec.FLAG_HAS_VALUE;
        data[8] = 0x03; data[9] = 0x02; // rank 515 > n = 2
        System.arraycopy(enc10, 0, data, 10, 4);

        var result = ColumnValueCodec.searchFixedIndexed(data, d,
                ColumnValueEncoder.encode(5, ColumnType.INT), null, FragmentSearchOp.CONTAINING);
        // row 0 (value 5) is visited once per rank slot → matches twice
        assertThat(result).containsOnly(0);
    }
}
