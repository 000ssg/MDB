package ssg.mdb.sql.api;

import ssg.mdb.api.ColumnDescriptor;
import ssg.mdb.api.MdbException;
import ssg.mdb.api.TableDescriptor;

import java.util.List;

/**
 * Read-only view of the schema: namespaces, tables, and columns.
 */
public interface SchemaView {

    /** List all namespaces in the given snapshot. */
    List<String> namespaces(String snapshot) throws MdbException;

    /** List all table names in a namespace. */
    List<String> tables(String snapshot, String namespace) throws MdbException;

    /** Load the full table descriptor. Returns null if the table has no schema. */
    TableDescriptor descriptor(String snapshot, String namespace, String table) throws MdbException;

    /** List all column descriptors for a table. */
    List<ColumnDescriptor> columns(String snapshot, String namespace, String table) throws MdbException;

    /** Look up a single column descriptor by name. Returns null if not found. */
    ColumnDescriptor column(String snapshot, String namespace, String table, String columnName) throws MdbException;
}
