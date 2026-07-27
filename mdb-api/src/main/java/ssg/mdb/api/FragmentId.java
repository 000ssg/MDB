package ssg.mdb.api;

/**
 * Uniquely identifies a fragment within the database.
 * A fragment holds up to {@link MdbConfig#rowsPerFragment()} rows of one column.
 *
 * @param snapshot    snapshot name (empty string = live data)
 * @param namespace   namespace name
 * @param table       table name
 * @param column      column name
 * @param fragmentId  zero-based fragment index within the column
 */
public record FragmentId(
        String snapshot,
        String namespace,
        String table,
        String column,
        long fragmentId
) {
    public FragmentId {
        if (snapshot == null) throw new IllegalArgumentException("snapshot must not be null");
        if (namespace == null || namespace.isBlank()) throw new IllegalArgumentException("namespace must not be blank");
        if (table == null || table.isBlank()) throw new IllegalArgumentException("table must not be blank");
        if (column == null || column.isBlank()) throw new IllegalArgumentException("column must not be blank");
        if (fragmentId < 0) throw new IllegalArgumentException("fragmentId must be >= 0");
    }

    /** Returns the file path relative to a base directory: snapshot/namespace/table/column/fragmentId.frag */
    public String toPath() {
        String snapshotPart = snapshot.isBlank() ? "_live" : snapshot;
        return snapshotPart + "/" + namespace + "/" + table + "/" + column + "/" + fragmentId + ".frag";
    }
}
