package ssg.mdb.stat.core;

import ssg.mdb.api.*;
import ssg.mdb.stat.api.OpType;
import ssg.mdb.stat.api.StatsRegistry;

import java.io.IOException;
import java.util.List;

/**
 * {@link FragmentStore} decorator that records operations into a {@link StatsRegistry}.
 *
 * <p>Delegates every call to the wrapped store and records the appropriate counters via
 * {@link ssg.mdb.stat.api.ServerStats#recordOp}. Overhead is a single
 * {@link java.util.concurrent.atomic.AtomicLong#incrementAndGet()} per operation.
 */
public final class InstrumentedFragmentStore implements FragmentStore {

    private final FragmentStore delegate;
    private final StatsRegistry stats;

    public InstrumentedFragmentStore(FragmentStore delegate, StatsRegistry stats) {
        if (delegate == null) throw new IllegalArgumentException("delegate must not be null");
        if (stats == null) throw new IllegalArgumentException("stats must not be null");
        this.delegate = delegate;
        this.stats = stats;
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        Fragment f = delegate.load(id);
        if (f != null) {
            stats.serverStats().recordOp(OpType.LOAD, f.data().length, 1);
        }
        return f;
    }

    @Override
    public void save(Fragment f) throws MdbException {
        delegate.save(f);
        stats.serverStats().recordOp(OpType.SAVE, f.data().length, 1);
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        delegate.delete(id);
        stats.serverStats().recordOp(OpType.DELETE, 0, 1);
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        return delegate.exists(id);
    }

    @Override
    public List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        List<Long> result = delegate.searchFragments(req);
        stats.serverStats().recordOp(OpType.SEARCH, 0, result == null ? 0 : result.size());
        return result;
    }

    @Override
    public SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        return delegate.searchRows(req);
    }

    @Override
    public RowLocation lookupByPrimaryKey(String snapshot, String namespace, String table,
                                          List<byte[]> keyValues) throws MdbException {
        return delegate.lookupByPrimaryKey(snapshot, namespace, table, keyValues);
    }

    @Override
    public void materializeSnapshot(String sourceSnapshot, String targetSnapshot) throws MdbException {
        delegate.materializeSnapshot(sourceSnapshot, targetSnapshot);
    }

    @Override
    public VacuumResult vacuum(VacuumRequest req) throws MdbException {
        VacuumResult result = delegate.vacuum(req);
        stats.serverStats().recordOp(OpType.VACUUM, 0, 0);
        return result;
    }

    @Override
    public void drop(DropRequest req) throws MdbException {
        delegate.drop(req);
        stats.serverStats().recordOp(OpType.DROP, 0, 0);
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }

    /** Exposes the wrapped store (useful for testing / unwrapping). */
    public FragmentStore delegate() { return delegate; }

    /** Exposes the stats registry. */
    public StatsRegistry stats() { return stats; }
}
