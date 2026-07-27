package ssg.mdb.api;

import java.util.*;

/** Describes the schema of one table. Stored in JSON; loaded per-snapshot or per-transaction. */
public record TableDescriptor(
    String                    namespace,
    String                    table,
    List<ColumnDescriptor>    columns
) {
    /** Look up column descriptor by name. Returns null if not found. */
    public ColumnDescriptor column(String name) {
        return columns.stream().filter(c -> c.name().equals(name)).findFirst().orElse(null);
    }

    /** Returns column names in order. */
    public List<String> columnNames() {
        return columns.stream().map(ColumnDescriptor::name).toList();
    }
}
