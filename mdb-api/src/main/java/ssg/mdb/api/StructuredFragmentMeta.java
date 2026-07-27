package ssg.mdb.api;

/**
 * Metadata attached to a structured fragment.
 * This data is never compressed; it is stored and transmitted as raw bytes
 * so the server can compare min/max values without decompression.
 *
 * <p>Row flags encoding: 4 bits per row (nibble), packed 2 rows per byte (low nibble = row N,
 * high nibble = row N+1).
 *
 * <p>Nibble layout:
 * <ul>
 *   <li>Bit 3 (0x8): <b>modified flag</b> — set if the row was modified in this transaction</li>
 *   <li>Bits 2-0: <b>value state</b> — 0=NO_VALUE, 1=NULL, 2=DEFAULT, 3=HAS_VALUE</li>
 * </ul>
 */
public record StructuredFragmentMeta(
    byte[]        minValue,        // raw bytes, comparable binary encoding
    byte[]        maxValue,        // raw bytes, comparable binary encoding
    long          countAll,
    long          countInserted,
    long          countModified,
    long          countDeleted,
    long          countUpserted,
    FragmentState state,
    long          lastChangeMs,
    byte[]        rowFlags,        // ceil(countAll/2) bytes, 4 bits per row; may be null/empty
    long          nextRowIndex     // 0=new/empty, -1=full, N>0=next available slot
) {
    /**
     * Compact constructor: default nextRowIndex to 0 for backward-compat callers
     * that don't supply it.
     */
    public StructuredFragmentMeta(
            byte[] minValue, byte[] maxValue,
            long countAll, long countInserted, long countModified,
            long countDeleted, long countUpserted,
            FragmentState state, long lastChangeMs,
            byte[] rowFlags) {
        this(minValue, maxValue, countAll, countInserted, countModified,
             countDeleted, countUpserted, state, lastChangeMs, rowFlags, 0L);
    }
    public enum FragmentState {
        NEW,
        /** Partial fragment — defined for completeness; not yet implemented. */
        PARTIAL,
        DELETED
    }

    // ── nibble value-state constants (bits 2-0 of the 4-bit nibble) ──────────
    /** Value state: no value present; data bytes are zeroed. */
    public static final int FLAG_NO_VALUE  = 0;
    /** Value state: explicitly null; data bytes are zeroed. */
    public static final int FLAG_NULL      = 1;
    /** Value state: use column's default value from schema. */
    public static final int FLAG_DEFAULT   = 2;
    /** Value state: actual value is stored in data bytes. */
    public static final int FLAG_HAS_VALUE = 3;

    /** Bit 3 of the nibble: set when the row was modified in this transaction. */
    public static final int MODIFIED_BIT_NIBBLE = 0x08;

    // ── legacy aliases kept for source compatibility ──────────────────────────
    /** @deprecated Use {@link #FLAG_NO_VALUE} */
    @Deprecated public static final int FLAG_NULL_VALUE  = FLAG_NULL;
    /** @deprecated Use {@link #FLAG_HAS_VALUE} */
    @Deprecated public static final int FLAG_NOT_CHANGED = FLAG_HAS_VALUE;
    /** @deprecated Use {@code FLAG_HAS_VALUE | MODIFIED_BIT_NIBBLE} */
    @Deprecated public static final int FLAG_MODIFIED    = FLAG_HAS_VALUE | MODIFIED_BIT_NIBBLE;

    // ── nibble helpers ────────────────────────────────────────────────────────

    /** Extract the value-state bits (2-0) from a 4-bit nibble. */
    public static int valueState(int nibble) { return nibble & 0x07; }

    /** Return true if the modified bit (bit 3) is set in the nibble. */
    public static boolean isModified(int nibble) { return (nibble & MODIFIED_BIT_NIBBLE) != 0; }

    /** Compose a nibble from a value-state and a modified flag. */
    public static int makeNibble(int state, boolean modified) {
        return (state & 0x07) | (modified ? MODIFIED_BIT_NIBBLE : 0);
    }

    // ── row-flag accessors ────────────────────────────────────────────────────

    /** Returns the 4-bit nibble for the given row index (0-based). */
    public int rowFlag(int rowIndex) {
        if (rowFlags == null || rowIndex < 0) return FLAG_NO_VALUE;
        int byteIdx = rowIndex / 2;
        if (byteIdx >= rowFlags.length) return FLAG_NO_VALUE;
        return (rowIndex % 2 == 0) ? (rowFlags[byteIdx] & 0x0F) : ((rowFlags[byteIdx] >> 4) & 0x0F);
    }

    /**
     * Write a 4-bit nibble flag for the given row index into the {@code rowFlags} array.
     * The array must be pre-allocated to at least {@code ceil((rowIndex+1)/2)} bytes.
     *
     * @param flags      mutable rowFlags array
     * @param rowIndex   0-based row index
     * @param nibble     4-bit flag value (bits 3-0; upper bits ignored)
     */
    public static void setRowFlag(byte[] flags, int rowIndex, int nibble) {
        int byteIdx = rowIndex / 2;
        int v = nibble & 0x0F;
        if (rowIndex % 2 == 0) {
            flags[byteIdx] = (byte)((flags[byteIdx] & 0xF0) | v);
        } else {
            flags[byteIdx] = (byte)((flags[byteIdx] & 0x0F) | (v << 4));
        }
    }
}
