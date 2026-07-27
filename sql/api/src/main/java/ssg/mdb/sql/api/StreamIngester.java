package ssg.mdb.sql.api;

import ssg.mdb.api.MdbException;

/**
 * Stream ingester for high-throughput row insertion.
 *
 * <p>Rows are buffered internally and flushed to column fragments when the buffer is full
 * or when {@link #flush} is called explicitly.
 */
public interface StreamIngester {

    /**
     * Ingest a single row.
     *
     * @param namespace  namespace
     * @param table      table name
     * @param timestampMs  event timestamp in milliseconds since epoch
     * @param values     column values (excluding the implicit _ts timestamp column)
     */
    void ingest(String namespace, String table, long timestampMs, Object[] values) throws MdbException;

    /**
     * Flush all buffered rows for the given table to persistent fragments.
     */
    void flush(String namespace, String table) throws MdbException;

    /**
     * Flush all buffered rows for all tables.
     */
    void flushAll() throws MdbException;
}
