package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.cache.CachingFragmentStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Embedded MDB server: FileFragmentStore + cache + JavaTxHandler,
 * accessed via direct Java method calls (no sockets, no shmem).
 *
 * <p>Thread-safe. All fragment operations delegate to the shared FileFragmentStore
 * wrapped in a CachingFragmentStore. The transaction manager is TransactionManagerImpl
 * (via JavaTxHandler).
 *
 * <p>Distinct from {@code java-inmem}:
 * <ul>
 *   <li>{@code java-inmem} uses {@link InMemoryFragmentStore} — no files, no persistence.
 *   <li>{@code java-direct} uses {@link FileFragmentStore} — file-backed, persistent, zero IPC.
 * </ul>
 *
 * <p>Use this variant for embedded / in-process use cases where persistence is required
 * but IPC overhead (sockets, shmem) is unacceptable.
 */
public final class DirectMdbServer implements FragmentStore, AutoCloseable {

    private final FileFragmentStore    fileStore;
    private final CachingFragmentStore cachedStore;
    private final JavaTxHandler        txHandler;

    /**
     * Create a DirectMdbServer backed by files under {@code basePath},
     * using a cache configuration with write-behind disabled (packing disabled) so
     * that all saves go directly to individual fragment files. This ensures that
     * vacuum, drop, and exists operate on a consistent on-disk state without needing
     * explicit flush calls across the entire cache.
     *
     * <p>Read cache is still enabled for load performance. Use
     * {@link #DirectMdbServer(Path, CacheConfig)} to supply a custom configuration.
     */
    public DirectMdbServer(Path basePath) {
        this(basePath, CacheConfig.defaults()
            .withWriteCacheEnabled(false)
            .withPackingEnabled(false));
    }

    /**
     * Create a DirectMdbServer backed by files under {@code basePath}
     * with the given cache configuration.
     */
    public DirectMdbServer(Path basePath, CacheConfig cacheConfig) {
        this.fileStore   = new FileFragmentStore(basePath);
        this.cachedStore = new CachingFragmentStore(fileStore, cacheConfig, basePath);
        FileTableDescriptorStore tds = fileStore.tableDescriptorStore();
        this.txHandler   = new JavaTxHandler(cachedStore, fileStore, tds);
    }

    // ── FragmentStore delegation ───────────────────────────────────────────────

    @Override
    public void save(Fragment fragment) throws MdbException {
        cachedStore.save(fragment);
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        return cachedStore.load(id);
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        cachedStore.delete(id);
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        return cachedStore.exists(id);
    }

    @Override
    public List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        return fileStore.searchFragments(req);
    }

    @Override
    public SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        return fileStore.searchRows(req);
    }

    @Override
    public RowLocation lookupByPrimaryKey(String snapshot, String namespace, String table,
                                          List<byte[]> keyValues) throws MdbException {
        return fileStore.lookupByPrimaryKey(snapshot, namespace, table, keyValues);
    }

    @Override
    public VacuumResult vacuum(VacuumRequest req) throws MdbException {
        return fileStore.vacuum(req);
    }

    @Override
    public void drop(DropRequest req) throws MdbException {
        fileStore.drop(req);
    }

    @Override
    public void materializeSnapshot(String sourceSnapshot, String targetSnapshot)
            throws MdbException {
        fileStore.materializeSnapshot(sourceSnapshot, targetSnapshot);
    }

    /** Expose the underlying FileTableDescriptorStore (needed by schema setup in tests). */
    public FileTableDescriptorStore tableDescriptorStore() {
        return fileStore.tableDescriptorStore();
    }

    // ── Transaction support ────────────────────────────────────────────────────

    /**
     * Commit a transaction: flush cache → conflict-check → merge into target.
     *
     * @return 0 = ok, -1 = conflict, -2 = I/O error
     */
    public int commitTx(String txSnapshot, String targetSnapshot) {
        return txHandler.commitTx(txSnapshot, targetSnapshot);
    }

    /**
     * Roll back a transaction (discards all fragments under {@code txSnapshot}).
     */
    public void rollbackTx(String txSnapshot) {
        txHandler.rollbackTx(txSnapshot);
    }

    /**
     * Commit a transaction as a delta snapshot.
     *
     * @return delta snapshot name, or null on failure
     */
    public String commitDeltaTx(String txSnapshot, String targetSnapshot) {
        return txHandler.commitDeltaTx(txSnapshot, targetSnapshot);
    }

    // ── AutoCloseable ──────────────────────────────────────────────────────────

    @Override
    public void close() throws IOException {
        try {
            cachedStore.close();
        } catch (IOException e) {
            throw e;
        }
    }
}
