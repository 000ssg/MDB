package ssg.mdb.api;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Encodes/decodes the partial fragment wire format ({@code .pfrag}).
 *
 * <p>A partial fragment contains only a SUBSET of rows from a full fragment, together with an
 * uncompressed integer index that maps each partial position to its row index in the full
 * fragment.  Partial fragments are never stored permanently on disk; they are always merged
 * into the corresponding full {@code .sfrag} at save time.
 *
 * <pre>
 * Binary layout:
 * [8]  PFRAG_MAGIC  (LE int64)
 * [4]  header_size  (LE int32 — bytes after byte-12 up to data)
 * [8]  full_row_count  (LE int64 — total rows in the corresponding FULL fragment)
 * [8]  partial_count   (LE int64 — number of rows in THIS partial fragment)
 * [4]  state           (LE int32: 0=NEW, 1=PARTIAL, 2=DELETED)
 * [8]  last_change_ms  (LE int64)
 * [4]  row_index_size  (LE int32 — must equal partial_count × 4)
 * [row_index_size bytes] row_index  (LE int32[], uncompressed; row_index[i] = full row index for partial entry i)
 * [4]  row_flags_size  (LE int32 — ceil(partial_count/2) bytes)
 * [row_flags_size bytes] row_flags (same nibble format as sfrag, but for partial rows only)
 * --- data at byte 12 + header_size ---
 * [...]  column data for ONLY the partial_count rows (same ColumnValueCodec format)
 * </pre>
 */
public final class PartialFragmentPayload {

    /** Magic bytes identifying a partial fragment: "MDBPFRAG" as LE int64. */
    public static final long PFRAG_MAGIC = 0x47415246_50424D4CL;  // "LMBPFRAG" LE

    private PartialFragmentPayload() {}

    /** Returns true if the bytes start with the partial-fragment magic marker. */
    public static boolean isPartial(byte[] bytes) {
        if (bytes == null || bytes.length < 8) return false;
        long magic = ByteBuffer.wrap(bytes, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        return magic == PFRAG_MAGIC;
    }

    /**
     * Encode a partial fragment into a single byte array.
     *
     * @param meta  partial fragment metadata (including rowIndex and rowFlags)
     * @param data  column-data entries for the partial rows only
     * @return encoded {@code .pfrag} bytes
     */
    public static byte[] encode(PartialFragmentMeta meta, byte[] data) {
        int[] rowIndex = meta.rowIndex() != null ? meta.rowIndex() : new int[0];
        byte[] rowFlags = meta.rowFlags() != null ? meta.rowFlags() : new byte[0];

        int rowIndexBytes = rowIndex.length * 4;
        int headerSize = 8           // full_row_count
                       + 8           // partial_count
                       + 4           // state
                       + 8           // last_change_ms
                       + 4 + rowIndexBytes  // row_index_size + row_index
                       + 4 + rowFlags.length; // row_flags_size + row_flags

        int totalSize = 8 + 4 + headerSize + data.length;
        byte[] out = new byte[totalSize];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);

        buf.putLong(PFRAG_MAGIC);
        buf.putInt(headerSize);
        buf.putLong(meta.fullRowCount());
        buf.putLong(meta.partialCount());
        buf.putInt(meta.state() != null ? meta.state().ordinal() : 0);
        buf.putLong(meta.lastChangeMs());
        buf.putInt(rowIndexBytes);
        for (int idx : rowIndex) buf.putInt(idx);
        buf.putInt(rowFlags.length);
        buf.put(rowFlags);
        buf.put(data);

        return out;
    }

    /**
     * Decode a partial fragment payload.
     *
     * @param pfrag  bytes starting with PFRAG_MAGIC
     * @return decoded meta + data
     * @throws IllegalArgumentException if not a valid partial fragment
     */
    public static PartialFragmentDecoded decode(byte[] pfrag) {
        if (!isPartial(pfrag)) {
            throw new IllegalArgumentException("Not a partial fragment payload");
        }
        ByteBuffer buf = ByteBuffer.wrap(pfrag).order(ByteOrder.LITTLE_ENDIAN);
        buf.getLong(); // magic
        int headerSize = buf.getInt();
        int prefixEnd = 12 + headerSize;

        long fullRowCount = buf.getLong();
        long partialCount = buf.getLong();

        int stateOrd = buf.getInt();
        StructuredFragmentMeta.FragmentState state = StructuredFragmentMeta.FragmentState.values()[
            Math.min(stateOrd, StructuredFragmentMeta.FragmentState.values().length - 1)];

        long lastChangeMs = buf.getLong();

        int rowIndexSize = buf.getInt();
        int rowIndexLen = rowIndexSize / 4;
        int[] rowIndex = new int[rowIndexLen];
        for (int i = 0; i < rowIndexLen; i++) rowIndex[i] = buf.getInt();

        int rowFlagsSize = buf.getInt();
        byte[] rowFlags = new byte[rowFlagsSize];
        buf.get(rowFlags);

        PartialFragmentMeta meta = new PartialFragmentMeta(
            fullRowCount, partialCount, state, lastChangeMs,
            rowIndex, rowFlagsSize > 0 ? rowFlags : null);

        byte[] data = new byte[pfrag.length - prefixEnd];
        System.arraycopy(pfrag, prefixEnd, data, 0, data.length);

        return new PartialFragmentDecoded(meta, data);
    }

    // ── inner records ─────────────────────────────────────────────────────────

    /**
     * Metadata for a partial fragment.
     *
     * @param fullRowCount  total rows in the corresponding full fragment
     * @param partialCount  number of rows in this partial fragment
     * @param state         fragment state
     * @param lastChangeMs  last-change timestamp
     * @param rowIndex      maps partial position i → full fragment row index
     * @param rowFlags      per-row nibble flags for partial rows (same encoding as sfrag)
     */
    public record PartialFragmentMeta(
        long fullRowCount,
        long partialCount,
        StructuredFragmentMeta.FragmentState state,
        long lastChangeMs,
        int[] rowIndex,
        byte[] rowFlags
    ) {}

    /**
     * Result of decoding a partial fragment.
     *
     * @param meta  decoded metadata
     * @param data  column-data entries for the partial rows only
     */
    public record PartialFragmentDecoded(PartialFragmentMeta meta, byte[] data) {}
}
