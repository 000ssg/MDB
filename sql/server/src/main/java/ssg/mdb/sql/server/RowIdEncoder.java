package ssg.mdb.sql.server;

/**
 * Utility for encoding and decoding row IDs.
 *
 * <p>A row ID is a 64-bit long that packs {@code (fragmentId, rowIndex)} as:
 * {@code rowId = (fragmentId << rowBits) | rowIndex}
 *
 * <p>{@code rowBits} is the number of bits allocated to the row index within one fragment.
 * The convention from {@link ssg.mdb.api.ColumnDescriptor#rowBits()} defaults to 32.
 */
public final class RowIdEncoder {

    private RowIdEncoder() {}

    /**
     * Encode a (fragmentId, rowIndex) pair into a row ID.
     *
     * @param fragmentId  1-based fragment identifier (>= 0)
     * @param rowIndex    0-based row index within the fragment
     * @param rowBits     bits allocated to row index (1–62)
     * @return encoded row ID
     */
    public static long encode(long fragmentId, long rowIndex, int rowBits) {
        return (fragmentId << rowBits) | rowIndex;
    }

    /**
     * Extract the fragment ID from a row ID.
     *
     * @param rowId    encoded row ID
     * @param rowBits  bits allocated to row index
     * @return fragment ID
     */
    public static long fragmentId(long rowId, int rowBits) {
        return rowId >>> rowBits;
    }

    /**
     * Extract the row index from a row ID.
     *
     * @param rowId    encoded row ID
     * @param rowBits  bits allocated to row index
     * @return row index within its fragment
     */
    public static long rowIndex(long rowId, int rowBits) {
        return rowId & ((1L << rowBits) - 1);
    }
}
