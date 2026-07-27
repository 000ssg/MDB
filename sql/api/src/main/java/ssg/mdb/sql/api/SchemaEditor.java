package ssg.mdb.sql.api;

import ssg.mdb.api.ColumnDescriptor;
import ssg.mdb.api.MdbException;
import ssg.mdb.api.TableDescriptor;

/**
 * Mutable schema operations: create/drop tables, add/drop/rename columns.
 */
public interface SchemaEditor {

    /** Create a new table from the given descriptor. */
    void createTable(String snapshot, String namespace, String table, TableDescriptor descriptor) throws MdbException;

    /** Drop a table and all its column data. */
    void dropTable(String snapshot, String namespace, String table) throws MdbException;

    /** Add a column to an existing table (schema-only; existing rows get null for the new column). */
    void addColumn(String snapshot, String namespace, String table, ColumnDescriptor column) throws MdbException;

    /** Remove a column from the schema (schema-only; fragment files are NOT deleted). */
    void dropColumn(String snapshot, String namespace, String table, String columnName) throws MdbException;

    /** Rename a column in the schema. */
    void renameColumn(String snapshot, String namespace, String table, String oldName, String newName) throws MdbException;
}
