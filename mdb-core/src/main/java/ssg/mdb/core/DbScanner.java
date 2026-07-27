package ssg.mdb.core;

import java.util.ArrayList;
import java.util.List;

/** Walks the full DB structure and returns a {@link DbScanResult}. */
public class DbScanner {

    private final NamespaceRegistry namespaceRegistry;
    private final SnapshotRegistry snapshotRegistry;
    private final FragmentRegistry fragmentRegistry;

    public DbScanner(NamespaceRegistry namespaceRegistry,
                     SnapshotRegistry snapshotRegistry,
                     FragmentRegistry fragmentRegistry) {
        this.namespaceRegistry = namespaceRegistry;
        this.snapshotRegistry = snapshotRegistry;
        this.fragmentRegistry = fragmentRegistry;
    }

    public DbScanResult scan() { return scan(""); }

    public DbScanResult scan(String snapshot) {
        List<DbScanResult.NamespaceScan> nss = new ArrayList<>();
        for (String ns : namespaceRegistry.namespaces()) {
            List<DbScanResult.TableScan> tables = new ArrayList<>();
            for (String table : namespaceRegistry.tables(ns)) {
                List<DbScanResult.ColumnScan> cols = new ArrayList<>();
                for (String col : namespaceRegistry.columns(ns, table)) {
                    int count = fragmentRegistry.fragmentCount(snapshot, ns, table, col);
                    cols.add(new DbScanResult.ColumnScan(col, count));
                }
                tables.add(new DbScanResult.TableScan(table, cols));
            }
            nss.add(new DbScanResult.NamespaceScan(ns, tables));
        }
        return new DbScanResult(snapshotRegistry.snapshots(), nss);
    }
}
