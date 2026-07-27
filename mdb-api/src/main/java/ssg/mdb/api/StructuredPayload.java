package ssg.mdb.api;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Encodes/decodes the structured fragment wire format.
 *
 * <pre>
 * [8 bytes]  magic    = STRUCT_MAGIC (LE int64)
 * [4 bytes]  header_size (LE int32) — byte count of the header that follows (NOT including these 12 bytes)
 * [4 bytes]  min_size (LE int32)
 * [min_size bytes] min_value
 * [4 bytes]  max_size (LE int32)
 * [max_size bytes] max_value
 * [8 bytes]  count_all       (LE int64)
 * [8 bytes]  count_inserted  (LE int64)
 * [8 bytes]  count_modified  (LE int64)
 * [8 bytes]  count_deleted   (LE int64)
 * [8 bytes]  count_upserted  (LE int64)
 * [4 bytes]  state           (LE int32: 0=NEW, 1=PARTIAL, 2=DELETED)
 * [8 bytes]  last_change_ms  (LE int64)
 * [4 bytes]  row_flags_size  (LE int32)
 * [row_flags_size bytes] row_flags
 * --- header ends here ---
 * [remaining bytes] fragment data
 * </pre>
 */
public final class StructuredPayload {

    /** Magic bytes identifying a structured payload: "SMDB_FBD" as LE int64. */
    public static final long STRUCT_MAGIC = 0x4642445F42444D53L;

    private StructuredPayload() {}

    /** Returns true if the bytes start with the structured magic marker. */
    public static boolean isStructured(byte[] payload) {
        if (payload == null || payload.length < 12) return false;
        long magic = ByteBuffer.wrap(payload, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        return magic == STRUCT_MAGIC;
    }

    /**
     * Encode structured metadata + data into a single byte array.
     * The resulting array can be stored on disk or sent over the wire.
     */
    public static byte[] encode(StructuredFragmentMeta meta, byte[] data) {
        byte[] minVal = meta.minValue() != null ? meta.minValue() : new byte[0];
        byte[] maxVal = meta.maxValue() != null ? meta.maxValue() : new byte[0];
        byte[] rowFlags = meta.rowFlags() != null ? meta.rowFlags() : new byte[0];

        // header_size = fixed fields + variable fields
        int headerSize = 4 + minVal.length   // min_size + min_value
                       + 4 + maxVal.length   // max_size + max_value
                       + 8 + 8 + 8 + 8 + 8  // counts (5 × int64)
                       + 4                   // state
                       + 8                   // last_change_ms
                       + 4 + rowFlags.length // row_flags_size + row_flags
                       + 8;                  // next_row_index

        int totalSize = 8 + 4 + headerSize + data.length; // magic + header_size_field + header + data
        byte[] out = new byte[totalSize];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);

        buf.putLong(STRUCT_MAGIC);
        buf.putInt(headerSize);
        buf.putInt(minVal.length);
        buf.put(minVal);
        buf.putInt(maxVal.length);
        buf.put(maxVal);
        buf.putLong(meta.countAll());
        buf.putLong(meta.countInserted());
        buf.putLong(meta.countModified());
        buf.putLong(meta.countDeleted());
        buf.putLong(meta.countUpserted());
        buf.putInt(meta.state() != null ? meta.state().ordinal() : 0);
        buf.putLong(meta.lastChangeMs());
        buf.putInt(rowFlags.length);
        buf.put(rowFlags);
        buf.putLong(meta.nextRowIndex());
        buf.put(data);

        return out;
    }

    /**
     * Decode a structured payload.
     * @return a two-element array: [0] = StructuredFragmentMeta, [1] = byte[] data
     * @throws IllegalArgumentException if the payload is not structured or malformed
     */
    public static Object[] decode(byte[] payload) {
        if (!isStructured(payload)) {
            throw new IllegalArgumentException("Not a structured payload");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        buf.getLong(); // magic
        int headerSize = buf.getInt();
        int prefixEnd = 12 + headerSize; // position where data starts

        int minSize = buf.getInt();
        byte[] minVal = new byte[minSize];
        buf.get(minVal);

        int maxSize = buf.getInt();
        byte[] maxVal = new byte[maxSize];
        buf.get(maxVal);

        long countAll       = buf.getLong();
        long countInserted  = buf.getLong();
        long countModified  = buf.getLong();
        long countDeleted   = buf.getLong();
        long countUpserted  = buf.getLong();

        int stateOrd = buf.getInt();
        StructuredFragmentMeta.FragmentState state = StructuredFragmentMeta.FragmentState.values()[
            Math.min(stateOrd, StructuredFragmentMeta.FragmentState.values().length - 1)];

        long lastChangeMs = buf.getLong();

        int rowFlagsSize = buf.getInt();
        byte[] rowFlags = new byte[rowFlagsSize];
        buf.get(rowFlags);

        // nextRowIndex was added later; default to 0 if not present (backward compat)
        long nextRowIndex = 0L;
        if (buf.position() + 8 <= prefixEnd) {
            nextRowIndex = buf.getLong();
        }

        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            minVal, maxVal, countAll, countInserted, countModified,
            countDeleted, countUpserted, state, lastChangeMs,
            rowFlagsSize > 0 ? rowFlags : null, nextRowIndex);

        byte[] data = new byte[payload.length - prefixEnd];
        System.arraycopy(payload, prefixEnd, data, 0, data.length);

        return new Object[]{ meta, data };
    }

    /**
     * Split a (possibly structured) payload into header bytes and data bytes
     * without full decoding.  If not structured, headerBytes is empty and
     * dataBytes equals the full payload.
     */
    public static SplitView split(byte[] payload) {
        if (!isStructured(payload)) {
            return new SplitView(new byte[0], payload, false);
        }
        ByteBuffer buf = ByteBuffer.wrap(payload, 8, 4).order(ByteOrder.LITTLE_ENDIAN);
        int headerSize = buf.getInt();
        int prefixEnd = 12 + headerSize;
        byte[] header = new byte[prefixEnd];
        byte[] data = new byte[payload.length - prefixEnd];
        System.arraycopy(payload, 0, header, 0, prefixEnd);
        System.arraycopy(payload, prefixEnd, data, 0, data.length);
        return new SplitView(header, data, true);
    }

    public record SplitView(byte[] header, byte[] data, boolean structured) {
        /** Reassemble header + (possibly recompressed) data. */
        public byte[] reassemble(byte[] newData) {
            if (!structured) return newData;
            byte[] result = new byte[header.length + newData.length];
            System.arraycopy(header, 0, result, 0, header.length);
            System.arraycopy(newData, 0, result, header.length, newData.length);
            return result;
        }
    }
}
