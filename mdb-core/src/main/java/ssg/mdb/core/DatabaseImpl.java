package ssg.mdb.core;

import ssg.mdb.api.*;

import java.util.List;

/**
 * Top-level database manager. Owns schema registries and a {@link ColumnDataManager}.
 */
public class DatabaseImpl implements DatabaseStructure {

    private final NamespaceRegistry namespaceRegistry = new NamespaceRegistry();
    private final SnapshotRegistry snapshotRegistry = new SnapshotRegistry();
    private final FragmentRegistry fragmentRegistry = new FragmentRegistry();
    private final ColumnDataManager columnDataManager;
    private final DbScanner scanner;

    public DatabaseImpl(FragmentStore store, MdbConfig config) {
        this.columnDataManager = new ColumnDataManager(store, fragmentRegistry, config.rowsPerFragment());
        this.scanner = new DbScanner(namespaceRegistry, snapshotRegistry, fragmentRegistry);
    }

    public void createNamespace(String namespace) { namespaceRegistry.addNamespace(namespace); }

    public void createTable(String namespace, String table) {
        namespaceRegistry.addNamespace(namespace);
        namespaceRegistry.addTable(namespace, table);
    }

    public void createColumn(String namespace, String table, String column) {
        namespaceRegistry.addColumn(namespace, table, column);
    }

    public void createSnapshot(String snapshotName) throws MdbException {
        snapshotRegistry.addSnapshot(snapshotName);
        for (String ns : namespaceRegistry.namespaces()) {
            for (String table : namespaceRegistry.tables(ns)) {
                for (String col : namespaceRegistry.columns(ns, table)) {
                    for (long idx : fragmentRegistry.fragmentIndices("", ns, table, col)) {
                        fragmentRegistry.register(new FragmentId(snapshotName, ns, table, col, idx));
                    }
                }
            }
        }
    }

    public void dropSnapshot(String snapshotName) throws MdbException {
        for (String ns : namespaceRegistry.namespaces()) {
            for (String table : namespaceRegistry.tables(ns)) {
                for (String col : namespaceRegistry.columns(ns, table)) {
                    columnDataManager.deleteColumn(snapshotName, ns, table, col);
                }
            }
        }
        snapshotRegistry.removeSnapshot(snapshotName);
    }

    public void dropDatabase() throws MdbException {
        for (String snap : List.copyOf(snapshotRegistry.snapshots())) {
            dropSnapshot(snap);
        }
        for (String ns : List.copyOf(namespaceRegistry.namespaces())) {
            for (String table : List.copyOf(namespaceRegistry.tables(ns))) {
                for (String col : List.copyOf(namespaceRegistry.columns(ns, table))) {
                    columnDataManager.deleteColumn("", ns, table, col);
                }
                namespaceRegistry.removeTable(ns, table);
            }
            namespaceRegistry.removeNamespace(ns);
        }
    }

    public ColumnDataManager columnDataManager() { return columnDataManager; }
    public DbScanner scanner() { return scanner; }

    @Override public List<String> snapshots() { return snapshotRegistry.snapshots(); }
    @Override public List<String> namespaces() { return namespaceRegistry.namespaces(); }
    @Override public List<String> tables(String namespace) { return namespaceRegistry.tables(namespace); }
    @Override public List<String> columns(String namespace, String table) { return namespaceRegistry.columns(namespace, table); }
    @Override public int fragmentCount(String namespace, String table, String column) { return fragmentRegistry.fragmentCount("", namespace, table, column); }
    @Override public int fragmentCount(String snapshot, String namespace, String table, String column) { return fragmentRegistry.fragmentCount(snapshot, namespace, table, column); }
}
