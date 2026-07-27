package ssg.mdb.api;

import java.util.List;

/**
 * Request to search fragments by min/max value across one or more columns.
 *
 * <p>Fragment IDs are the same across all columns of a table for the same row range.
 * If a column has no fragment for a given ID, that column has no values for those rows.
 */
public record FragmentSearchRequest(
    String           snapshot,
    String           namespace,
    String           table,
    List<String>     columns,        // 1 or more column names to search against
    FragmentSearchOp op,
    byte[]           value1,         // primary search value (all ops)
    byte[]           value2,         // secondary value (IN_RANGE, OUT_OF_RANGE only; null otherwise)
    List<String>     resultColumns,  // columns to include in RowResult (null = IDs only)
    boolean          async           // if true, return a search token instead of waiting
) {
    /** Backwards-compatible constructor without resultColumns/async. */
    public FragmentSearchRequest(String snapshot, String namespace, String table,
                                  List<String> columns, FragmentSearchOp op,
                                  byte[] value1, byte[] value2) {
        this(snapshot, namespace, table, columns, op, value1, value2, null, false);
    }
}
