package ssg.mdb.cache;

import ssg.mdb.api.*;
import ssg.mdb.api.SnapshotFlushable;
import ssg.mdb.cache.events.FragmentCacheHitEvent;
import ssg.mdb.cache.events.FragmentCacheMissEvent;

import java.io.IOException;
import java.nio.file.Path;

/**
 * {@link FragmentStore} decorator that adds read cache and write queue with pack-file support.
 *
 * <p>Use {@link CacheConfig#defaults()} for typical workloads or {@link CacheConfig#disabled()}
 * for baseline performance measurements.
 */
public final class CachingFragmentStore implements FragmentStore, SnapshotFlushable {

    private final FragmentStore delegate;
    private final CacheConfig config;
    private final FragmentReadCache readCache;     // null if readCacheEnabled=false
    private final FragmentWriteCache writeCache;   // null if writeCacheEnabled=false
    private final PackIndex packIndex;
    private final Path basePath;

    public CachingFragmentStore(FragmentStore delegate, CacheConfig config, Path basePath) {
        // Detect conflicting write caches: stacking two write-behind queues causes
        // cross-client stale reads and double flush latency.
        if (config.writeCacheEnabled()
                && delegate instanceof CachingFragmentStore inner
                && inner.isWriteCacheEnabled()) {
            throw new CacheConfigConflictException(
                "Both this CachingFragmentStore and its delegate have write caching enabled. " +
                "Use writeCacheEnabled=false on one layer, or CacheConfig.disabled() for the inner " +
                "store. Two write-behind queues cause cross-client stale reads and double flush latency.");
        }
        this.delegate = delegate;
        this.config = config;
        this.basePath = basePath;
        this.packIndex = new PackIndex();

        this.readCache = config.readCacheEnabled() ? new FragmentReadCache(config) : null;
        this.writeCache = config.writeCacheEnabled()
            ? new FragmentWriteCache(delegate, config, basePath, packIndex)
            : null;

        // Scan for existing pack files
        try { packIndex.scanAndBuild(basePath); }
        catch (IOException ignored) {}
    }

    /** Returns true if this store has a write-behind queue enabled. */
    public boolean isWriteCacheEnabled() { return writeCache != null; }

    @Override
    public void save(Fragment f) throws MdbException {
        // Invalidate read cache entry (we're overwriting)
        if (readCache != null) readCache.invalidate(f.id().toPath());
        if (writeCache != null) {
            writeCache.enqueue(f);
        } else {
            delegate.save(f);
        }
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        String path = id.toPath();

        // 1. Check read cache
        if (readCache != null) {
            byte[] cached = readCache.get(path);
            if (cached != null) {
                FragmentCacheHitEvent evt = new FragmentCacheHitEvent();
                if (evt.isEnabled()) {
                    evt.begin();
                    evt.fragmentPath = path;
                    evt.dataSizeBytes = cached.length;
                    evt.commit();
                }
                return Fragment.uncompressed(id, cached);
            }
            FragmentCacheMissEvent miss = new FragmentCacheMissEvent();
            if (miss.isEnabled()) {
                miss.begin();
                miss.fragmentPath = path;
                miss.commit();
            }
        }

        // 2. Check write queue (fragment not yet flushed)
        if (writeCache != null) {
            Fragment queued = writeCache.peek(path);
            if (queued != null) return queued;
        }

        // 3. Check pack index
        PackIndex.Entry pe = packIndex.lookup(path);
        if (pe != null) {
            try {
                Fragment f = new PackFileReader(pe.packFile()).load(id);
                if (f != null && readCache != null) readCache.put(path, f.data());
                return f;
            } catch (java.io.IOException e) {
                throw new MdbException("Failed to read from pack file", e);
            }
        }

        // 4. Delegate (individual .frag file)
        Fragment f = delegate.load(id);
        if (f != null && readCache != null) readCache.put(path, f.data());
        return f;
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        if (readCache != null) readCache.invalidate(id.toPath());
        packIndex.remove(id.toPath());
        delegate.delete(id);
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        if (writeCache != null && writeCache.peek(id.toPath()) != null) return true;
        if (packIndex.lookup(id.toPath()) != null) return true;
        return delegate.exists(id);
    }

    /** Flush all pending writes immediately. */
    public void flush() throws MdbException {
        if (writeCache != null) writeCache.flush();
    }

    /**
     * Flush all write-queued fragments for the given snapshot to disk immediately.
     * Used by transaction managers before committing or rolling back a tx snapshot.
     */
    public void flushSnapshot(String snapshot) throws MdbException {
        if (writeCache != null) writeCache.flushSnapshot(snapshot);
    }

    public CacheStats readCacheStats() {
        return readCache != null ? readCache.stats() : CacheStats.EMPTY;
    }

    @Override
    public void close() throws IOException {
        if (writeCache != null) writeCache.close();
        delegate.close();
    }
}
