package ssg.mdb.sql.api;

/**
 * Result of a row scan operation.
 *
 * @param rowIds  row IDs in the same order as {@code rows}
 * @param rows    decoded row values; each {@code Object[]} has one element per column
 */
public record RowScanResult(long[] rowIds, java.util.List<Object[]> rows) {}
