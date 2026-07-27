package ssg.mdb.sql.server;

import ssg.mdb.api.ColumnDescriptor;
import ssg.mdb.api.TableDescriptor;

/**
 * Listener for schema change events produced by {@link SchemaChangePublisher}.
 */
public interface SchemaChangeListener {

    /** Called after a table has been created. */
    void onTableCreated(String snapshot, String namespace, String table, TableDescriptor descriptor);

    /** Called after a table has been dropped. */
    void onTableDropped(String snapshot, String namespace, String table);

    /** Called after a column has been added to a table. */
    void onColumnAdded(String snapshot, String namespace, String table, ColumnDescriptor column);

    /** Called after a column has been dropped from a table. */
    void onColumnDropped(String snapshot, String namespace, String table, String columnName);
}
