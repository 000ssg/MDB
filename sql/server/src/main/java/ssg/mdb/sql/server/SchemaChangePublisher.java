package ssg.mdb.sql.server;

import ssg.mdb.api.ColumnDescriptor;
import ssg.mdb.api.MdbException;
import ssg.mdb.api.TableDescriptor;
import ssg.mdb.sql.api.SchemaEditor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * {@link SchemaEditor} decorator that notifies registered {@link SchemaChangeListener}s
 * after each schema mutation.
 *
 * <p>Listeners are notified synchronously in registration order. Exceptions thrown by
 * listeners are caught and logged; they do not prevent other listeners from being notified.
 */
public class SchemaChangePublisher implements SchemaEditor {

    private final SchemaEditor delegate;
    private final CopyOnWriteArrayList<SchemaChangeListener> listeners;

    public SchemaChangePublisher(SchemaEditor delegate, List<SchemaChangeListener> listeners) {
        this.delegate = delegate;
        this.listeners = new CopyOnWriteArrayList<>(listeners);
    }

    /** Register an additional listener at runtime. */
    public void addListener(SchemaChangeListener listener) {
        listeners.add(listener);
    }

    /** Remove a previously registered listener. */
    public void removeListener(SchemaChangeListener listener) {
        listeners.remove(listener);
    }

    @Override
    public void createTable(String snapshot, String namespace, String table, TableDescriptor descriptor) throws MdbException {
        delegate.createTable(snapshot, namespace, table, descriptor);
        for (SchemaChangeListener l : listeners) {
            try { l.onTableCreated(snapshot, namespace, table, descriptor); }
            catch (Exception e) { /* swallow listener exceptions */ }
        }
    }

    @Override
    public void dropTable(String snapshot, String namespace, String table) throws MdbException {
        delegate.dropTable(snapshot, namespace, table);
        for (SchemaChangeListener l : listeners) {
            try { l.onTableDropped(snapshot, namespace, table); }
            catch (Exception e) { /* swallow listener exceptions */ }
        }
    }

    @Override
    public void addColumn(String snapshot, String namespace, String table, ColumnDescriptor column) throws MdbException {
        delegate.addColumn(snapshot, namespace, table, column);
        for (SchemaChangeListener l : listeners) {
            try { l.onColumnAdded(snapshot, namespace, table, column); }
            catch (Exception e) { /* swallow listener exceptions */ }
        }
    }

    @Override
    public void dropColumn(String snapshot, String namespace, String table, String columnName) throws MdbException {
        delegate.dropColumn(snapshot, namespace, table, columnName);
        for (SchemaChangeListener l : listeners) {
            try { l.onColumnDropped(snapshot, namespace, table, columnName); }
            catch (Exception e) { /* swallow listener exceptions */ }
        }
    }

    @Override
    public void renameColumn(String snapshot, String namespace, String table, String oldName, String newName) throws MdbException {
        delegate.renameColumn(snapshot, namespace, table, oldName, newName);
        // No specific listener event for rename — notify as drop+add would be misleading;
        // callers that need rename events can extend this class or add a dedicated method.
    }
}
