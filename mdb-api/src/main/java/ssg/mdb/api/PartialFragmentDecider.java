package ssg.mdb.api;

/**
 * Utility for deciding whether to encode a delta as a partial fragment.
 *
 * <p>A partial fragment is more efficient when only a small fraction of rows were
 * modified, because it avoids re-transmitting unchanged rows.
 */
public final class PartialFragmentDecider {

    /**
     * Threshold ratio below which partial fragments are preferred over full ones.
     * If {@code modifiedRows / totalRows < PARTIAL_THRESHOLD}, prefer partial.
     */
    public static final double PARTIAL_THRESHOLD = 0.25;

    private PartialFragmentDecider() {}

    /**
     * Returns {@code true} if a partial fragment is more efficient than a full one.
     *
     * @param modifiedRows  number of rows that were modified
     * @param totalRows     total number of rows in the full fragment
     */
    public static boolean preferPartial(int modifiedRows, int totalRows) {
        if (totalRows <= 0) return false;
        return (double) modifiedRows / totalRows < PARTIAL_THRESHOLD;
    }
}
