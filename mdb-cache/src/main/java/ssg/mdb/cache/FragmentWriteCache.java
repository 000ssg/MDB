package ssg.mdb.cache;

import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;
import ssg.mdb.api.FragmentStore;
import ssg.mdb.api.MdbException;
import ssg.mdb.cache.events.FragmentFlushEvent;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Accumulates {@link Fragment} objects and flushes them in batches to the delegate store.
 *
 * <p>When packing is enabled and sufficient fragments are queued, they are grouped into
 * {@code .pack} files rather than being written individually.
 *
 * <p><b>Write-behind semantics</b>: unflushed fragments are lost on JVM crash. See doc/CACHING.md.
 */
public final class FragmentWriteCache implements Closeable {

    private final FragmentStore delegate;
    private final CacheConfig config;
    private final Path basePath;
    private final PackIndex packIndex;

    // Ordered list for flush batching; concurrent map for O(1) lookup
    private final List<Fragment> queue = new LinkedList<>();
    private final ConcurrentHashMap<String, Fragment> quickLookup = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    private final ScheduledExecutorService executor;
    private volatile boolean closed = false;

    public FragmentWriteCache(FragmentStore delegate, CacheConfig config, Path basePath, PackIndex packIndex) {
        this.delegate = delegate;
        this.config = config;
        this.basePath = basePath;
        this.packIndex = packIndex;
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "mdb-write-cache-flush");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(
            () -> {
                try { flushInternal("TIMEOUT"); }
                catch (MdbException e) { /* log — background flush errors are non-fatal */ }
            },
            config.flushQueueTimeoutMs(),
            config.flushQueueTimeoutMs(),
            TimeUnit.MILLISECONDS
        );
    }

    public void enqueue(Fragment f) throws MdbException {
        List<Fragment> toFlush = null;
        synchronized (lock) {
            // Replace existing entry if same path
            String path = f.id().toPath();
            Fragment existing = quickLookup.remove(path);
            if (existing != null) queue.remove(existing);

            queue.add(f);
            quickLookup.put(path, f);

            if (queue.size() >= config.flushQueueMaxFragments()) {
                toFlush = drainQueue();
            }
        }
        if (toFlush != null) doFlush(toFlush, "SIZE");
    }

    /** Returns the queued fragment for the given path without removing it, or null. */
    public Fragment peek(String path) {
        return quickLookup.get(path);
    }

    /** Flush all queued fragments immediately. Blocks until flush completes. */
    public void flush() throws MdbException {
        List<Fragment> toFlush;
        synchronized (lock) { toFlush = drainQueue(); }
        if (!toFlush.isEmpty()) doFlush(toFlush, "MANUAL");
    }

    /**
     * Flush all queued fragments whose snapshot equals the given snapshot string.
     * Other queued fragments remain in the queue.
     */
    public void flushSnapshot(String snapshot) throws MdbException {
        List<Fragment> toFlush;
        synchronized (lock) {
            toFlush = queue.stream()
                .filter(f -> f.id().snapshot().equals(snapshot))
                .toList();
            toFlush.forEach(f -> {
                queue.remove(f);
                quickLookup.remove(f.id().toPath());
            });
        }
        if (!toFlush.isEmpty()) doFlush(toFlush, "TX_COMMIT");
    }

    @Override
    public void close() throws IOException {
        closed = true;
        executor.shutdown();
        try {
            flush();
        } catch (MdbException e) {
            throw new IOException("Flush on close failed", e);
        }
        try { executor.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    // ── internals ──────────────────────────────────────────────────────────────

    private void flushInternal(String trigger) throws MdbException {
        List<Fragment> toFlush;
        synchronized (lock) { toFlush = drainQueue(); }
        if (!toFlush.isEmpty()) doFlush(toFlush, trigger);
    }

    private List<Fragment> drainQueue() {
        List<Fragment> drained = new ArrayList<>(queue);
        queue.clear();
        quickLookup.clear();
        return drained;
    }

    private void doFlush(List<Fragment> fragments, String trigger) throws MdbException {
        if (fragments.isEmpty()) return;

        FragmentFlushEvent evt = new FragmentFlushEvent();
        evt.begin();
        evt.trigger = trigger;
        evt.fragmentCount = fragments.size();
        long totalBytes = fragments.stream().mapToLong(f -> f.data().length).sum();
        evt.totalBytes = totalBytes;

        if (config.packingEnabled() && fragments.size() >= config.packMinFragments()) {
            // Write as pack files grouped by snapshot
            Map<String, List<Fragment>> bySnapshot = new LinkedHashMap<>();
            for (Fragment f : fragments) {
                bySnapshot.computeIfAbsent(f.id().snapshot(), k -> new ArrayList<>()).add(f);
            }

            Path packsDir = basePath.resolve("_packs");
            String lastPackFile = null;
            for (Map.Entry<String, List<Fragment>> e : bySnapshot.entrySet()) {
                List<Fragment> group = e.getValue();
                // Split if exceeds pack max size
                List<List<Fragment>> batches = splitBySize(group, config.packMaxSizeBytes());
                for (List<Fragment> batch : batches) {
                    try {
                        String uuid = UUID.randomUUID().toString();
                        Path packFile = packsDir.resolve(uuid + ".pack");
                        Files.createDirectories(packFile.getParent());
                        long written = PackFileWriter.write(packFile, batch);

                        // Register in pack index
                        long dataSectionStart = (long) PackFormat.HEADER_SIZE +
                                (long) batch.size() * PackFormat.ENTRY_SIZE;
                        long cursor = 0;
                        for (Fragment f : batch) {
                            packIndex.register(f.id().toPath(), packFile, dataSectionStart + cursor, f.data().length);
                            cursor += f.data().length;
                        }
                        lastPackFile = packFile.toString();
                    } catch (IOException ex) {
                        throw new MdbException("Pack file write failed", ex);
                    }
                }
            }
            evt.packed = true;
            evt.packFile = lastPackFile;
        } else {
            // Write individually to delegate
            for (Fragment f : fragments) delegate.save(f);
            evt.packed = false;
        }

        evt.commit();
    }

    private List<List<Fragment>> splitBySize(List<Fragment> fragments, long maxSizeBytes) {
        List<List<Fragment>> batches = new ArrayList<>();
        List<Fragment> current = new ArrayList<>();
        long currentSize = 0;
        for (Fragment f : fragments) {
            if (!current.isEmpty() && currentSize + f.data().length > maxSizeBytes) {
                batches.add(current);
                current = new ArrayList<>();
                currentSize = 0;
            }
            current.add(f);
            currentSize += f.data().length;
        }
        if (!current.isEmpty()) batches.add(current);
        return batches;
    }
}
