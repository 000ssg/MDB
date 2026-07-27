package ssg.mdb.api;

import java.util.Map;

/**
 * A single row result from a {@link FragmentStore#searchRows} operation.
 *
 * <p>{@code columnValues} contains encoded column values for the columns requested
 * via {@link FragmentSearchRequest#resultColumns()}. If no result columns were
 * requested ({@code null}), this map is empty and only fragmentId/rowIndex are set.
 */
public record RowResult(
    long                 fragmentId,
    long                 rowIndex,
    Map<String, byte[]>  columnValues  // encoded (comparable) values per requested column
) {}
