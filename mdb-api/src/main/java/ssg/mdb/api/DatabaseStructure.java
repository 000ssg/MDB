package ssg.mdb.api;

import java.util.List;

/** Read-only view of the logical database structure. */
public interface DatabaseStructure {
    List<String> snapshots();
    List<String> namespaces();
    List<String> tables(String namespace);
    List<String> columns(String namespace, String table);
    int fragmentCount(String namespace, String table, String column);
    int fragmentCount(String snapshot, String namespace, String table, String column);
}
