package ssg.mdb.sql.api;

import ssg.mdb.api.FragmentSearchRequest;
import ssg.mdb.api.MdbException;

/**
 * Row-oriented store over a column-store backend.
 *
 * <p>Row IDs are opaque longs that encode (fragmentId, rowIndex) — see {@link ssg.mdb.sql.server.RowIdEncoder}.
 */
public interface RowStore {

    /**
     * Insert a row and return its assigned row ID.
     *
     * @param snapshot  snapshot name (empty = _live)
     * @param ns        namespace
     * @param table     table name
     * @param values    column values in descriptor column order
     * @return assigned row ID
     */
    long insertRow(String snapshot, String ns, String table, Object[] values) throws MdbException;

    /**
     * Read a single row by its row ID.
     *
     * @return column values in descriptor column order, or null if not found
     */
    Object[] readRow(String snapshot, String ns, String table, long rowId) throws MdbException;

    /**
     * Update a row in place.
     *
     * @param values  new column values in descriptor column order
     */
    void updateRow(String snapshot, String ns, String table, long rowId, Object[] values) throws MdbException;

    /**
     * Mark a row as deleted.
     */
    void deleteRow(String snapshot, String ns, String table, long rowId) throws MdbException;

    /**
     * Scan all (non-deleted) rows in a table.
     */
    RowScanResult scanRows(String snapshot, String ns, String table) throws MdbException;

    /**
     * Find rows matching a column predicate.
     *
     * @param req  predicate over one or more columns
     * @return matching rows with their row IDs
     */
    RowScanResult findRows(FragmentSearchRequest req) throws MdbException;
}
