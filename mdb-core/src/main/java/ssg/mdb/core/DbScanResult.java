package ssg.mdb.core;

import java.util.List;

/** Immutable snapshot of the full DB structure. */
public record DbScanResult(List<String> snapshots, List<NamespaceScan> namespaces) {
    public record NamespaceScan(String name, List<TableScan> tables) {}
    public record TableScan(String name, List<ColumnScan> columns) {}
    public record ColumnScan(String name, int fragmentCount) {}
}
