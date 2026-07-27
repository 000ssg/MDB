package ssg.mdb.api;

/**
 * Resolves table descriptors for schema-aware operations.
 *
 * <p>Resolution order: per-transaction descriptor (if exists) → snapshot descriptor
 * → parent snapshot descriptor (walking up) → null (no descriptor = untyped).
 */
public interface TableDescriptorStore {
    /**
     * Load the descriptor for a table in the given snapshot.
     * Returns null if no descriptor exists (table is untyped).
     */
    TableDescriptor load(String snapshot, String namespace, String table) throws MdbException;

    /** Save a descriptor (e.g., within a transaction snapshot). */
    void save(String snapshot, TableDescriptor descriptor) throws MdbException;
}
