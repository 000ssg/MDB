package ssg.mdb.api;

/**
 * Request to drop a table's data or schema+data.
 */
public record DropRequest(
    String  snapshot,
    String  namespace,
    String  table,
    boolean dropSchema   // true = drop schema + data; false = truncate (data only)
) {
    public static DropRequest truncate(String snapshot, String namespace, String table) {
        return new DropRequest(snapshot, namespace, table, false);
    }

    public static DropRequest dropTable(String snapshot, String namespace, String table) {
        return new DropRequest(snapshot, namespace, table, true);
    }
}
