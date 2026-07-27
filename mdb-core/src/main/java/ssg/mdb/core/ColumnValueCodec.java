package ssg.mdb.core;

import ssg.mdb.api.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/**
 * Encodes and decodes column values in the fragment binary format,
 * with optional rank-prefix support for indexed columns.
 *
 * <p>For columns with {@code descriptor.indexed() == true}, each stored row value
 * is prefixed with a <b>2-byte LE unsigned short</b> indicating the row's
 * sorted rank within the fragment (0 = smallest, N-1 = largest).
 * Format: {@code [uint16 LE rank][value bytes]}.
 *
 * <p>The rank is computed externally via {@link #computeRanks(List, ColumnDescriptor)}
 * and passed to encoding methods.
 */
public final class ColumnValueCodec {

    private ColumnValueCodec() {}

    // ── per-entry byte flag constants ─────────────────────────────────────────
    //
    // Layout of the 1-byte flag stored before each row's data bytes:
    //   bit 7     : modified flag (1 = row was modified in this transaction)
    //   bits 6-3  : reserved (always 0)
    //   bits 2-0  : value state enum
    //
    /** Value state: no value present; data bytes are/should be zeroed. */
    public static final byte FLAG_NO_VALUE  = 0;      // 0b0_000_0000
    /** Value state: explicitly null; data bytes are/should be zeroed. */
    public static final byte FLAG_NULL      = 1;      // 0b0_000_0001
    /** Value state: use column's default value from schema; data bytes are zeroed. */
    public static final byte FLAG_DEFAULT   = 2;      // 0b0_000_0010
    /** Value state: actual value is stored in the following data bytes. */
    public static final byte FLAG_HAS_VALUE = 3;      // 0b0_000_0011
    /** Bit mask for the modified flag (bit 7). */
    public static final byte MODIFIED_BIT  = (byte) 0x80;

    /** Extract the value-state bits (2-0) from a flag byte. */
    public static byte valueState(byte flag) { return (byte)(flag & 0x07); }

    /** Return true if the modified bit (bit 7) is set. */
    public static boolean isModified(byte flag) { return (flag & 0xFF & 0x80) != 0; }

    /** Compose a flag byte from a value-state and a modified indicator. */
    public static byte makeFlag(byte state, boolean modified) {
        return (byte)((state & 0x07) | (modified ? 0x80 : 0));
    }

    // ── private helpers for "no value" checks ────────────────────────────────

    private static boolean isAbsent(byte flag) {
        byte state = valueState(flag);
        return state == FLAG_NO_VALUE || state == FLAG_NULL;
    }

    // ── rank prefix helpers ───────────────────────────────────────────────────

    /**
     * Compute sorted ranks for a list of column values.
     *
     * <p>Returns an int[] of length {@code values.size()} where element {@code i}
     * is the 0-based rank of {@code values.get(i)} when sorted in ascending order
     * using unsigned byte comparison of the encoded form.
     *
     * <p>Null values sort last (highest rank).
     */
    public static int[] computeRanks(List<Object> values, ColumnDescriptor desc) {
        int n = values.size();
        // Build (encodedBytes, originalIndex) pairs
        byte[][] encoded = new byte[n][];
        for (int i = 0; i < n; i++) {
            Object v = values.get(i);
            encoded[i] = (v == null) ? null : ColumnValueEncoder.encode(v, desc.type());
        }

        // Sort indices by encoded bytes (nulls last)
        Integer[] indices = new Integer[n];
        for (int i = 0; i < n; i++) indices[i] = i;
        Arrays.sort(indices, (a, b) -> {
            byte[] ba = encoded[a];
            byte[] bb = encoded[b];
            if (ba == null && bb == null) return 0;
            if (ba == null) return 1;   // nulls last
            if (bb == null) return -1;
            return Arrays.compareUnsigned(ba, bb);
        });

        int[] ranks = new int[n];
        for (int rank = 0; rank < n; rank++) {
            ranks[indices[rank]] = rank;
        }
        return ranks;
    }

    /**
     * Prepend a 2-byte LE rank prefix to an already-encoded value byte array.
     *
     * @param rank  0-based rank (0..65535)
     * @param value already-encoded value bytes (may be empty for null)
     * @return new byte array: [rank_lo, rank_hi, value...]
     */
    public static byte[] prependRank(int rank, byte[] value) {
        byte[] out = new byte[2 + value.length];
        out[0] = (byte)(rank & 0xFF);
        out[1] = (byte)((rank >> 8) & 0xFF);
        System.arraycopy(value, 0, out, 2, value.length);
        return out;
    }

    /**
     * Read the 2-byte LE rank prefix from the given {@link ByteSlice}, advancing its offset.
     *
     * @return the rank as an unsigned int (0..65535)
     */
    public static int decodeRank(ByteSlice in) {
        int lo = in.readUByte();
        int hi = in.readUByte();
        return lo | (hi << 8);
    }

    /**
     * Decode the rank prefix and then decode the value for a fixed-size type.
     *
     * @param in   ByteSlice positioned at start of [rank][encoded_value]
     * @param desc column descriptor (must have fixed-size type)
     * @return decoded value object
     */
    public static Object decodeValueSkipRank(ByteSlice in, ColumnDescriptor desc) {
        decodeRank(in); // skip rank
        int valueLen = fixedValueSize(desc.type());
        return ColumnValueEncoder.decodeFrom(in, desc.type(), valueLen);
    }

    // ── fixed-size fragment re-encoding with ranks ────────────────────────────

    /**
     * Re-encode a fixed-size (non-TEXT/BYTE_ARRAY) fragment data array, inserting
     * rank prefixes for an indexed column.
     *
     * <p>Input format (per row): {@code [1-byte flag][fixed-size value]}.
     * Output format (per row): {@code [1-byte flag][2-byte LE rank][fixed-size value]}.
     *
     * <p>Null / no-value rows receive rank 0 (they sort last by convention).
     */
    public static byte[] addRankPrefixesFixed(byte[] data, ColumnDescriptor desc) {
        int valueSize = fixedValueSize(desc.type());
        int inEntrySize = 1 + valueSize;
        int outEntrySize = 1 + 2 + valueSize;
        int n = data.length / inEntrySize;

        // Collect values for rank computation
        List<Object> values = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int off = i * inEntrySize;
            byte flag = data[off];
            if (isAbsent(flag)) {
                values.add(null); // NO_VALUE or NULL — rank them last
            } else {
                byte[] enc = Arrays.copyOfRange(data, off + 1, off + inEntrySize);
                values.add(ColumnValueEncoder.decode(enc, desc.type()));
            }
        }

        int[] ranks = computeRanks(values, desc);

        byte[] out = new byte[n * outEntrySize];
        for (int i = 0; i < n; i++) {
            int inOff  = i * inEntrySize;
            int outOff = i * outEntrySize;
            byte flag  = data[inOff];
            out[outOff] = flag;
            int rank = ranks[i];
            out[outOff + 1] = (byte)(rank & 0xFF);
            out[outOff + 2] = (byte)((rank >> 8) & 0xFF);
            System.arraycopy(data, inOff + 1, out, outOff + 3, valueSize);
        }
        return out;
    }

    /**
     * Remove rank prefixes from a fixed-size indexed column fragment.
     * Inverse of {@link #addRankPrefixesFixed}.
     */
    public static byte[] removeRankPrefixesFixed(byte[] data, ColumnDescriptor desc) {
        int valueSize = fixedValueSize(desc.type());
        int inEntrySize = 1 + 2 + valueSize;
        int outEntrySize = 1 + valueSize;
        int n = data.length / inEntrySize;

        byte[] out = new byte[n * outEntrySize];
        for (int i = 0; i < n; i++) {
            int inOff  = i * inEntrySize;
            int outOff = i * outEntrySize;
            out[outOff] = data[inOff]; // flag
            System.arraycopy(data, inOff + 3, out, outOff + 1, valueSize);
        }
        return out;
    }

    /**
     * Re-encode a variable-size (TEXT or BYTE_ARRAY) fragment data, inserting rank
     * prefixes for an indexed column.
     *
     * <p>Input layout: {@code [n(4)][offsets(n*4)][entries...]}.
     * Each entry: {@code [flag(1)][length(4 LE)][bytes]}.
     * Output is the same structure but each entry gains a 2-byte rank prefix after the flag.
     * Output entry: {@code [flag(1)][rank_lo(1)][rank_hi(1)][length(4 LE)][bytes]}.
     */
    public static byte[] addRankPrefixesVariable(byte[] data, ColumnDescriptor desc) {
        if (data.length < 4) return data;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int n = buf.getInt();
        if (n <= 0) return data;

        // Read offsets
        int[] offsets = new int[n];
        for (int i = 0; i < n; i++) offsets[i] = buf.getInt();
        int base = 4 + n * 4;

        // Collect values for rank computation
        List<Object> values = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int absOff = base + offsets[i];
            if (absOff >= data.length) { values.add(null); continue; }
            byte flag = data[absOff];
            if (isAbsent(flag)) {
                values.add(null);
            } else {
                if (absOff + 5 > data.length) { values.add(null); continue; }
                int len = ByteBuffer.wrap(data, absOff + 1, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (len < 0 || absOff + 5 + len > data.length) { values.add(null); continue; }
                byte[] valBytes = Arrays.copyOfRange(data, absOff + 5, absOff + 5 + len);
                values.add(ColumnValueEncoder.decode(valBytes, desc.type()));
            }
        }

        int[] ranks = computeRanks(values, desc);

        // Build output: each entry gains 2 extra bytes for rank
        List<byte[]> outEntries = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int absOff = base + offsets[i];
            byte flag = (absOff < data.length) ? data[absOff] : 0;
            if (isAbsent(flag) || absOff + 5 > data.length) {
                // null / no-value: output [flag][0][0]
                outEntries.add(new byte[]{flag, (byte)(ranks[i] & 0xFF), (byte)((ranks[i] >> 8) & 0xFF)});
            } else {
                int len = ByteBuffer.wrap(data, absOff + 1, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                byte[] entry = new byte[3 + 4 + len]; // flag + rank(2) + len(4) + bytes
                entry[0] = flag;
                entry[1] = (byte)(ranks[i] & 0xFF);
                entry[2] = (byte)((ranks[i] >> 8) & 0xFF);
                System.arraycopy(data, absOff + 1, entry, 3, 4 + Math.max(0, len));
                outEntries.add(entry);
            }
        }

        int totalEntryBytes = outEntries.stream().mapToInt(e -> e.length).sum();
        ByteBuffer out = ByteBuffer.allocate(4 + n * 4 + totalEntryBytes).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(n);
        int off = 0;
        for (byte[] e : outEntries) { out.putInt(off); off += e.length; }
        for (byte[] e : outEntries) out.put(e);
        return out.array();
    }

    // ── binary search helpers for indexed search ──────────────────────────────

    /**
     * For a fixed-size indexed column fragment, find the first row index whose
     * encoded value (after the rank prefix) is {@code >= searchValue} using binary
     * search on the rank order.
     *
     * <p>The fragment must have been written with {@link #addRankPrefixesFixed}.
     * Binary search is on the rank (sorted order), not the original row index.
     *
     * @return list of original row indices matching {@code predicate}
     */
    public static List<Integer> searchFixedIndexed(byte[] data, ColumnDescriptor desc,
                                                    byte[] value1, byte[] value2,
                                                    FragmentSearchOp op) {
        int valueSize = fixedValueSize(desc.type());
        int entrySize = 1 + 2 + valueSize;
        int n = data.length / entrySize;
        if (n == 0) return List.of();

        // Build sorted-order array (by rank -> row index)
        int[] sortedToRow = new int[n]; // sortedToRow[rank] = original row index
        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            int rank = (data[off + 1] & 0xFF) | ((data[off + 2] & 0xFF) << 8);
            if (rank < n) sortedToRow[rank] = i;
        }

        // Get encoded value for each row in sorted order
        // We'll do linear scan on sorted order; for large N binary search is possible
        List<Integer> result = new ArrayList<>();
        for (int rank = 0; rank < n; rank++) {
            int rowIdx = sortedToRow[rank];
            int off = rowIdx * entrySize;
            byte flag = data[off];
            if (isAbsent(flag)) continue; // skip no-value / null
            byte[] enc = Arrays.copyOfRange(data, off + 3, off + 3 + valueSize);
            if (matchOp(op, enc, value1, value2)) {
                result.add(rowIdx);
            }
        }
        return result;
    }

    // ── internal helpers ──────────────────────────────────────────────────────

    private static boolean matchOp(FragmentSearchOp op, byte[] enc, byte[] v1, byte[] v2) {
        return switch (op) {
            case CONTAINING     -> Arrays.equals(enc, v1);
            case IN_RANGE       -> Arrays.compareUnsigned(enc, v1) >= 0
                                && Arrays.compareUnsigned(enc, v2) <= 0;
            case ABOVE_OR_EQUAL -> Arrays.compareUnsigned(enc, v1) >= 0;
            case ABOVE          -> Arrays.compareUnsigned(enc, v1) > 0;
            case BELOW_OR_EQUAL -> Arrays.compareUnsigned(enc, v1) <= 0;
            case BELOW          -> Arrays.compareUnsigned(enc, v1) < 0;
            default             -> false;
        };
    }

    public static int fixedValueSize(ColumnType type) {
        return switch (type) {
            case BOOLEAN -> 1;
            case BYTE -> 1;
            case CHAR -> 2;
            case INT -> 4;
            case LONG, DOUBLE, REFERENCE -> 8;
            default -> 8;
        };
    }
}
