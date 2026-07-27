package ssg.mdb.api;

import java.io.Closeable;
import java.util.List;

/**
 * Abstraction over the fragment persistence mechanism.
 */
public interface FragmentStore extends Closeable {
    void save(Fragment fragment) throws MdbException;
    Fragment load(FragmentId id) throws MdbException;
    void delete(FragmentId id) throws MdbException;
    boolean exists(FragmentId id) throws MdbException;

    /**
     * Search for fragment IDs matching the given criteria.
     * Only structured fragments (.sfrag files) are searched.
     * Returns a sorted list of matching fragment IDs.
     * Default implementation throws {@link UnsupportedOperationException}.
     */
    default List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        throw new UnsupportedOperationException("searchFragments not supported");
    }

    /**
     * Search for individual rows matching the given criteria, with optional column projection.
     *
     * <p>Uses indexed (rank-prefix) columns for O(log N) search when available,
     * falls back to linear scan otherwise.
     *
     * <p>Default implementation throws {@link UnsupportedOperationException}.
     */
    default SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        throw new UnsupportedOperationException("searchRows not supported");
    }

    /**
     * Look up a row by primary key.
     *
     * @param keyValues  encoded (comparable) byte arrays for each key column, in column order
     * @return location of the row, or null if not found or no PK index exists
     */
    default RowLocation lookupByPrimaryKey(String snapshot, String namespace, String table,
                                            List<byte[]> keyValues) throws MdbException {
        return null;
    }

    /**
     * Materialise a delta chain into a new flat snapshot.
     *
     * <p>Default implementation throws {@link UnsupportedOperationException}.
     */
    default void materializeSnapshot(String sourceSnapshot, String targetSnapshot)
            throws MdbException {
        throw new UnsupportedOperationException("materializeSnapshot not supported");
    }

    /**
     * Compact fragments to consecutive IDs and remap cross-table references.
     *
     * <p>Default implementation throws {@link UnsupportedOperationException}.
     */
    default VacuumResult vacuum(VacuumRequest req) throws MdbException {
        throw new UnsupportedOperationException("vacuum not supported");
    }

    /**
     * Drop a table's data and optionally its schema.
     *
     * <p>Default implementation throws {@link UnsupportedOperationException}.
     */
    default void drop(DropRequest req) throws MdbException {
        throw new UnsupportedOperationException("drop not supported");
    }

    /** Row location: (fragmentId, rowIndex). */
    record RowLocation(long fragmentId, long rowIndex) {}
}
