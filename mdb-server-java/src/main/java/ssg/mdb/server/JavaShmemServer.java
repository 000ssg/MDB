package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.cache.CachingFragmentStore;
import ssg.mdb.shmem.MappedBufferCleaner;
import ssg.mdb.shmem.ShmemLayout;

// mdb-api types used in vacuum/drop handlers:
// VacuumRequest, VacuumResult, VacuumScope, DropRequest, ReferentialIntegrityException

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Pure Java shared-memory server.
 *
 * <p>Creates/truncates the shmem file, writes the layout header, then starts
 * worker threads that poll command slots using synchronized CAS, mirroring the C++ server.
 *
 * <p>Status field CAS is done via per-slot locks on the Java side. Because the Java server
 * is the only writer of the shmem file, synchronized access is sufficient and avoids
 * unsafe memory access that can SIGSEGV on certain JVM versions.
 */
public class JavaShmemServer implements Closeable {

    // ── Config record ─────────────────────────────────────────────────────────
    public record Config(
        String shmemPath,
        String basePath,
        int commandSlots,
        long arenaSize,
        int rowsPerFragment,
        CompressionMode compressionMode,
        TransactionMode txMode,
        int workerThreads,
        CacheConfig cacheConfig
    ) {
        public static Builder builder() { return new Builder(); }

        public static class Builder {
            private String shmemPath;
            private String basePath;
            private int commandSlots = MdbConfig.DEFAULT_COMMAND_SLOTS;
            private long arenaSize = MdbConfig.DEFAULT_ARENA_SIZE;
            private int rowsPerFragment = MdbConfig.DEFAULT_ROWS_PER_FRAGMENT;
            private CompressionMode compressionMode = CompressionMode.SERVER_SIDE;
            private TransactionMode txMode = TransactionMode.NONE;
            private int workerThreads = Runtime.getRuntime().availableProcessors();
            private CacheConfig cacheConfig = CacheConfig.defaults();

            public Builder shmemPath(String v)     { shmemPath = v; return this; }
            public Builder basePath(String v)      { basePath = v; return this; }
            public Builder commandSlots(int v)     { commandSlots = v; return this; }
            public Builder arenaSize(long v)       { arenaSize = v; return this; }
            public Builder rowsPerFragment(int v)  { rowsPerFragment = v; return this; }
            public Builder compressionMode(CompressionMode v) { compressionMode = v; return this; }
            public Builder txMode(TransactionMode v) { txMode = v; return this; }
            public Builder workerThreads(int v)    { workerThreads = v; return this; }
            public Builder cacheConfig(CacheConfig v) { cacheConfig = v; return this; }

            public Config build() {
                if (shmemPath == null) throw new IllegalStateException("shmemPath required");
                if (basePath == null) throw new IllegalStateException("basePath required");
                int wt = Math.min(workerThreads, commandSlots);
                if (wt <= 0) wt = 1;
                return new Config(shmemPath, basePath, commandSlots, arenaSize,
                        rowsPerFragment, compressionMode, txMode, wt, cacheConfig);
            }
        }
    }

    // ── Fields ────────────────────────────────────────────────────────────────
    private final Config cfg;
    private MappedByteBuffer mem;
    private RandomAccessFile raf;
    private FileChannel channel;

    // Per-slot locks for synchronized CAS on status field
    private Object[] slotLocks;

    private FragmentStore store;
    private FileFragmentStore fileStore; // kept for listFragmentsInSnapshot
    private JavaTxHandler txHandler;

    /** Pending async search results: token -> SearchResult */
    private final ConcurrentHashMap<String, SearchResult> pendingSearches = new ConcurrentHashMap<>();

    /** If non-null, this store was injected from outside and must NOT be closed here. */
    private final FragmentStore injectedStore;

    private volatile boolean running;
    private ExecutorService workers;

    public JavaShmemServer(Config cfg) {
        this.cfg = cfg;
        this.injectedStore = null;
    }

    /**
     * Constructor that accepts an already-created shared store.
     * The store will NOT be closed when this server is closed.
     */
    public JavaShmemServer(Config cfg, FragmentStore store) {
        this.cfg = cfg;
        this.injectedStore = store;
    }

    /**
     * Initialize the shared memory file (creates/truncates), writes the header,
     * marks all slots FREE. Non-blocking.
     */
    public void initialize() throws IOException {
        java.nio.file.Path shmPath = java.nio.file.Path.of(cfg.shmemPath());
        java.nio.file.Files.deleteIfExists(shmPath);
        if (shmPath.getParent() != null) {
            java.nio.file.Files.createDirectories(shmPath.getParent());
        }

        long totalSize = shmemTotalSize();

        raf = new RandomAccessFile(cfg.shmemPath(), "rw");
        raf.setLength(totalSize);
        channel = raf.getChannel();
        mem = channel.map(FileChannel.MapMode.READ_WRITE, 0, totalSize);
        mem.order(ByteOrder.LITTLE_ENDIAN);

        // Write header
        long arenaOffset = (long) ShmemLayout.HEADER_SIZE + (long) cfg.commandSlots() * ShmemLayout.SLOT_SIZE;
        mem.putLong(ShmemLayout.HEADER_MAGIC, ShmemLayout.MAGIC);
        mem.putInt(ShmemLayout.HEADER_VERSION, ShmemLayout.VERSION);
        mem.putInt(ShmemLayout.HEADER_COMPRESSION_MODE, cfg.compressionMode() == CompressionMode.SERVER_SIDE ? 0 : 1);
        mem.putInt(ShmemLayout.HEADER_ROWS_PER_FRAGMENT, cfg.rowsPerFragment());
        mem.putInt(ShmemLayout.HEADER_COMMAND_SLOTS, cfg.commandSlots());
        mem.putLong(ShmemLayout.HEADER_ARENA_SIZE, cfg.arenaSize());
        mem.putLong(ShmemLayout.HEADER_ARENA_OFFSET, arenaOffset);
        mem.putInt(ShmemLayout.HEADER_TX_MODE,
            cfg.txMode() == TransactionMode.SERVER_SIDE ? ShmemLayout.TX_MODE_SERVER :
            cfg.txMode() == TransactionMode.CLIENT_SIDE ? ShmemLayout.TX_MODE_CLIENT :
            ShmemLayout.TX_MODE_NONE);
        mem.putInt(ShmemLayout.HEADER_STRUCTURED_SUPPORT, 1);
        mem.putInt(ShmemLayout.HEADER_DATA_TYPES_SUPPORT, 1);

        // Per-slot locks and initial status
        slotLocks = new Object[cfg.commandSlots()];
        for (int i = 0; i < cfg.commandSlots(); i++) {
            slotLocks[i] = new Object();
            int slotBase = (int) ShmemLayout.slotOffset(i);
            mem.putInt(slotBase + ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_FREE);
        }
        mem.force();

        // Initialize store — use injected store if one was provided
        Path base = Path.of(cfg.basePath());
        if (injectedStore != null) {
            this.store = injectedStore;
            // We still need a FileFragmentStore for listFragmentsInSnapshot
            this.fileStore = new FileFragmentStore(base);
        } else {
            this.fileStore = new FileFragmentStore(base);
            this.store = new CachingFragmentStore(fileStore, cfg.cacheConfig(), base);
        }
        // txHandler needs a CachingFragmentStore; downcast when possible, else skip flush
        CachingFragmentStore cachingStore = (store instanceof CachingFragmentStore cs) ? cs : null;
        // If injected store is not CachingFragmentStore, create a wrapper (write-cache disabled) for txHandler
        if (cachingStore == null) {
            cachingStore = new CachingFragmentStore(store, CacheConfig.disabled(), base);
        }
        FileTableDescriptorStore tds = fileStore.tableDescriptorStore();
        this.txHandler = new JavaTxHandler(cachingStore, fileStore, tds);
    }

    /**
     * Start worker threads.
     */
    public void start() {
        running = true;
        int n = cfg.workerThreads();
        workers = Executors.newFixedThreadPool(n, r -> {
            Thread t = new Thread(r, "mdb-shmem-worker");
            t.setDaemon(false);
            return t;
        });
        for (int i = 0; i < n; i++) workers.execute(this::workerLoop);
    }

    public void waitUntilStopped() {
        try {
            if (workers != null) workers.awaitTermination(Long.MAX_VALUE, TimeUnit.DAYS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running = false;
        if (workers != null) {
            workers.shutdown();
            try { workers.awaitTermination(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        try {
            // Only close the store if we created it (not injected from outside)
            if (store != null && injectedStore == null) store.close();
        } catch (IOException ignored) {}
        try {
            MappedBufferCleaner.unmap(mem);
            if (channel != null) channel.close();
            if (raf != null) raf.close();
        } catch (IOException ignored) {}
        MappedBufferCleaner.deleteMappedFile(java.nio.file.Path.of(cfg.shmemPath()));
    }

    // ── Worker loop ───────────────────────────────────────────────────────────

    private void workerLoop() {
        while (running) {
            boolean anyWork = false;
            for (int i = 0; i < cfg.commandSlots(); i++) {
                if (tryClaimSlot(i)) {
                    try {
                        processSlot(i);
                    } catch (Throwable t) {
                        setSlotStatus(i, ShmemLayout.STATUS_ERROR);
                    }
                    anyWork = true;
                }
            }
            if (!anyWork) LockSupport.parkNanos(200_000L);
        }
    }

    /**
     * CAS: if slot status == PENDING, set to IN_PROGRESS and return true.
     * Uses per-slot lock to serialize concurrent workers.
     */
    private boolean tryClaimSlot(int slotIdx) {
        synchronized (slotLocks[slotIdx]) {
            int base = (int) ShmemLayout.slotOffset(slotIdx);
            int status = mem.getInt(base + ShmemLayout.SLOT_STATUS);
            if (status == ShmemLayout.STATUS_PENDING) {
                mem.putInt(base + ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_IN_PROGRESS);
                return true;
            }
            return false;
        }
    }

    private void setSlotStatus(int slotIdx, int status) {
        int base = (int) ShmemLayout.slotOffset(slotIdx);
        mem.putInt(base + ShmemLayout.SLOT_STATUS, status);
        mem.force(); // Ensure client sees it
    }

    private void processSlot(int slotIdx) {
        int base = (int) ShmemLayout.slotOffset(slotIdx);
        int cmd = mem.getInt(base + ShmemLayout.SLOT_COMMAND_TYPE);

        switch (cmd) {
            case ShmemLayout.CMD_SAVE             -> handleSave(slotIdx, base);
            case ShmemLayout.CMD_LOAD             -> handleLoad(slotIdx, base);
            case ShmemLayout.CMD_DELETE           -> handleDelete(slotIdx, base);
            case ShmemLayout.CMD_EXISTS           -> handleExists(slotIdx, base);
            case ShmemLayout.CMD_SEARCH_FRAGMENTS -> handleSearchFragments(slotIdx, base);
            case ShmemLayout.CMD_CAPABILITIES     -> handleCapabilities(slotIdx, base);
            case ShmemLayout.CMD_VALIDATE_TX      -> handleValidateTx(slotIdx, base);
            case ShmemLayout.CMD_COMMIT_TX -> {
                String txSnap  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
                String target  = readString(base + ShmemLayout.SLOT_TX_TARGET, ShmemLayout.STRING_FIELD_LEN);
                int rc = txHandler.commitTx(txSnap, target);
                if (rc == -1) {
                    mem.putInt(base + ShmemLayout.SLOT_ERROR_CODE, 1);
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
                } else if (rc < 0) {
                    mem.putInt(base + ShmemLayout.SLOT_ERROR_CODE, 2);
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
                } else {
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
                }
            }
            case ShmemLayout.CMD_ROLLBACK_TX -> {
                String txSnap = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
                txHandler.rollbackTx(txSnap);
                setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
            }
            case ShmemLayout.CMD_SEARCH_ROWS        -> handleSearchRows(slotIdx, base);
            case ShmemLayout.CMD_SEARCH_POLL        -> handleSearchPoll(slotIdx, base);
            case ShmemLayout.CMD_COMMIT_DELTA_TX    -> {
                String txSnap  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
                String target  = readString(base + ShmemLayout.SLOT_TX_TARGET, ShmemLayout.STRING_FIELD_LEN);
                String deltaName = txHandler.commitDeltaTx(txSnap, target);
                if (deltaName == null) {
                    mem.putInt(base + ShmemLayout.SLOT_ERROR_CODE, 2);
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
                } else {
                    // Write delta name to arena
                    byte[] nameBytes = deltaName.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    long resOff = computeSlotArenaOffset(slotIdx);
                    writeArena(resOff, nameBytes);
                    mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
                    mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, nameBytes.length);
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
                }
            }
            case ShmemLayout.CMD_MATERIALIZE_SNAPSHOT -> {
                String source = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
                String target = readString(base + ShmemLayout.SLOT_TX_TARGET, ShmemLayout.STRING_FIELD_LEN);
                try {
                    fileStore.materializeSnapshot(source, target);
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
                } catch (Exception e) {
                    mem.putInt(base + ShmemLayout.SLOT_ERROR_CODE, 2);
                    setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
                }
            }
            case ShmemLayout.CMD_VACUUM -> handleVacuum(slotIdx, base);
            case ShmemLayout.CMD_DROP_TABLE_DATA -> handleDrop(slotIdx, base, false);
            case ShmemLayout.CMD_DROP_TABLE -> handleDrop(slotIdx, base, true);
            case ShmemLayout.CMD_SHUTDOWN -> {
                running = false;
                setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
            }
            default -> setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleSave(int slotIdx, int base) {
        try {
            FragmentId id = readFragmentId(base);
            long dataOffset = mem.getLong(base + ShmemLayout.SLOT_DATA_OFFSET);
            int dataSize = (int) mem.getLong(base + ShmemLayout.SLOT_DATA_SIZE);
            int algCode  = mem.getInt(base + ShmemLayout.SLOT_ALGORITHM);

            byte[] data = readArena(dataOffset, dataSize);

            if (cfg.compressionMode() == CompressionMode.CLIENT_SIDE) {
                // CLIENT_SIDE SAVE: client pre-compressed; store as-is.
            } else {
                // SERVER_SIDE SAVE: compress, but preserve structured header uncompressed
                CompressionCodec codec = CompressionHelper.codecForAlgCode(algCode);
                if (codec != null) {
                    StructuredPayload.SplitView split = StructuredPayload.split(data);
                    if (split.structured()) {
                        byte[] compressed = CompressionHelper.serverCompress(split.data(), codec);
                        data = split.reassemble(compressed);
                    } else {
                        data = CompressionHelper.serverCompress(data, codec);
                    }
                }
            }

            store.save(Fragment.uncompressed(id, data));
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleLoad(int slotIdx, int base) {
        try {
            FragmentId id = readFragmentId(base);
            int algCode = mem.getInt(base + ShmemLayout.SLOT_ALGORITHM);

            // Use raw bytes (header + possibly-compressed data) for the wire response
            byte[] rawStored = (store instanceof CachingFragmentStore cfs)
                ? loadRawFromStore(cfs, id)
                : loadRawFromFileStore(id);

            if (rawStored == null || rawStored.length == 0) {
                mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, 0L);
                setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
                return;
            }

            byte[] data = rawStored;
            int origSize = data.length;

            if (cfg.compressionMode() == CompressionMode.CLIENT_SIDE) {
                // CLIENT_SIDE LOAD: return bytes as-is.
            } else {
                // SERVER_SIDE LOAD: decompress, preserving structured header
                CompressionCodec codec = CompressionHelper.codecForAlgCode(algCode);
                if (codec != null) {
                    StructuredPayload.SplitView split = StructuredPayload.split(data);
                    if (split.structured()) {
                        if (split.data().length >= 4) {
                            byte[] decomp = CompressionHelper.serverDecompress(split.data(), codec);
                            data = split.reassemble(decomp);
                        }
                    } else if (data.length >= 4) {
                        origSize = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16)
                                 | ((data[2] & 0xFF) << 8)  |  (data[3] & 0xFF);
                        data = CompressionHelper.serverDecompress(data, codec);
                    }
                }
            }

            long arenaOffset = computeSlotArenaOffset(slotIdx);
            writeArena(arenaOffset, data);
            mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, arenaOffset);
            mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, data.length);
            mem.putLong(base + ShmemLayout.SLOT_ORIGINAL_SIZE, origSize);
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private byte[] loadRawFromStore(CachingFragmentStore cfs, FragmentId id) throws MdbException {
        return fileStore.loadRaw(id);
    }

    private byte[] loadRawFromFileStore(FragmentId id) throws MdbException {
        return fileStore.loadRaw(id);
    }

    private void handleSearchFragments(int slotIdx, int base) {
        try {
            String snapshot  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
            String namespace = readString(base + ShmemLayout.SLOT_NAMESPACE, ShmemLayout.STRING_FIELD_LEN);
            String table     = readString(base + ShmemLayout.SLOT_TABLE, ShmemLayout.STRING_FIELD_LEN);
            int opOrd        = mem.getInt(base + ShmemLayout.SLOT_SEARCH_OP);
            int v1Size       = mem.getInt(base + ShmemLayout.SLOT_SEARCH_VALUE1_SIZE);
            int v2Size       = mem.getInt(base + ShmemLayout.SLOT_SEARCH_VALUE2_SIZE);
            int colsLen      = mem.getInt(base + ShmemLayout.SLOT_SEARCH_COLUMNS_LEN);
            long arenaDataOffset = mem.getLong(base + ShmemLayout.SLOT_DATA_OFFSET);

            // Parse columns from arena
            java.util.List<String> columns = new java.util.ArrayList<>();
            int pos = 0;
            while (pos < colsLen) {
                StringBuilder sb = new StringBuilder();
                while (pos < colsLen) {
                    byte b = mem.get((int)(arenaDataOffset + pos++));
                    if (b == 0) break;
                    sb.append((char)(b & 0xFF));
                }
                if (sb.length() > 0) columns.add(sb.toString());
            }
            byte[] v1 = readArena(arenaDataOffset + colsLen, v1Size);
            byte[] v2 = v2Size > 0 ? readArena(arenaDataOffset + colsLen + v1Size, v2Size) : new byte[0];

            ssg.mdb.api.FragmentSearchOp op = ssg.mdb.api.FragmentSearchOp.values()[
                Math.min(opOrd, ssg.mdb.api.FragmentSearchOp.values().length - 1)];

            ssg.mdb.api.FragmentSearchRequest req = new ssg.mdb.api.FragmentSearchRequest(
                snapshot, namespace, table, columns, op, v1, v2.length > 0 ? v2 : null);

            java.util.List<Long> ids = fileStore.searchFragments(req);

            // Write results as LE int64 into arena
            long resOff = computeSlotArenaOffset(slotIdx);
            int resultSize = ids.size() * 8;
            java.nio.ByteBuffer tmp = java.nio.ByteBuffer.allocate(resultSize).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (long id : ids) tmp.putLong(id);
            tmp.flip();
            for (int i = 0; i < resultSize; i++) mem.put((int)(resOff + i), tmp.get(i));
            mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
            mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, resultSize);
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleCapabilities(int slotIdx, int base) {
        long resOff = computeSlotArenaOffset(slotIdx);
        mem.putInt((int) resOff, ShmemLayout.CAP_STRUCTURED | ShmemLayout.CAP_DATA_TYPES);
        mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
        mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, 4);
        setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
    }

    private void handleValidateTx(int slotIdx, int base) {
        try {
            String txSnap  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
            String target  = readString(base + ShmemLayout.SLOT_TX_TARGET, ShmemLayout.STRING_FIELD_LEN);
            ValidationReport report = txHandler.validateTx(txSnap, target);
            // Serialize report to JSON bytes in arena
            byte[] json = validationReportToJson(report);
            long resOff = computeSlotArenaOffset(slotIdx);
            writeArena(resOff, json);
            mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
            mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, json.length);
            if (report.passed()) {
                setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
            } else {
                mem.putInt(base + ShmemLayout.SLOT_ERROR_CODE, 10); // validation error
                setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
            }
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private byte[] validationReportToJson(ValidationReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"passed\":").append(report.passed()).append(",\"errors\":[");
        boolean first = true;
        for (var err : report.errors()) {
            if (!first) sb.append(",");
            first = false;
            sb.append("{\"rowIndex\":").append(err.rowIndex())
              .append(",\"columnName\":\"").append(err.columnName()).append("\"")
              .append(",\"message\":\"").append(err.message().replace("\"", "\\\"")).append("\"}");
        }
        sb.append("]}");
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private void handleSearchRows(int slotIdx, int base) {
        try {
            String snapshot  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
            String namespace = readString(base + ShmemLayout.SLOT_NAMESPACE, ShmemLayout.STRING_FIELD_LEN);
            String table     = readString(base + ShmemLayout.SLOT_TABLE, ShmemLayout.STRING_FIELD_LEN);
            int opOrd        = mem.getInt(base + ShmemLayout.SLOT_SEARCH_OP);
            int v1Size       = mem.getInt(base + ShmemLayout.SLOT_SEARCH_VALUE1_SIZE);
            int v2Size       = mem.getInt(base + ShmemLayout.SLOT_SEARCH_VALUE2_SIZE);
            int colsLen      = mem.getInt(base + ShmemLayout.SLOT_SEARCH_COLUMNS_LEN);
            long arenaDataOffset = mem.getLong(base + ShmemLayout.SLOT_DATA_OFFSET);
            boolean asyncReq = mem.get(base + ShmemLayout.SLOT_RESULT_BOOL) != 0;

            java.util.List<String> columns = new java.util.ArrayList<>();
            int pos = 0;
            while (pos < colsLen) {
                StringBuilder sb = new StringBuilder();
                while (pos < colsLen) {
                    byte b = mem.get((int)(arenaDataOffset + pos++));
                    if (b == 0) break;
                    sb.append((char)(b & 0xFF));
                }
                if (sb.length() > 0) columns.add(sb.toString());
            }
            byte[] v1 = readArena(arenaDataOffset + colsLen, v1Size);
            byte[] v2 = v2Size > 0 ? readArena(arenaDataOffset + colsLen + v1Size, v2Size) : new byte[0];
            ssg.mdb.api.FragmentSearchOp op = ssg.mdb.api.FragmentSearchOp.values()[
                Math.min(opOrd, ssg.mdb.api.FragmentSearchOp.values().length - 1)];
            ssg.mdb.api.FragmentSearchRequest req = new ssg.mdb.api.FragmentSearchRequest(
                snapshot, namespace, table, columns, op, v1, v2.length > 0 ? v2 : null,
                null, asyncReq);

            if (asyncReq) {
                String token = java.util.UUID.randomUUID().toString();
                pendingSearches.put(token, SearchResult.asyncPending(token));
                workers.submit(() -> {
                    try {
                        SearchResult result = fileStore.searchRows(req);
                        pendingSearches.put(token, result);
                    } catch (Exception e) {
                        pendingSearches.put(token, SearchResult.done(java.util.List.of()));
                    }
                });
                byte[] tokenBytes = token.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                long resOff = computeSlotArenaOffset(slotIdx);
                writeArena(resOff, tokenBytes);
                mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
                mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, tokenBytes.length);
                mem.put(base + ShmemLayout.SLOT_RESULT_BOOL, (byte) 0); // not complete
            } else {
                SearchResult result = fileStore.searchRows(req);
                byte[] json = searchResultToJson(result);
                long resOff = computeSlotArenaOffset(slotIdx);
                writeArena(resOff, json);
                mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
                mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, json.length);
                mem.put(base + ShmemLayout.SLOT_RESULT_BOOL, (byte) 1); // complete
            }
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleSearchPoll(int slotIdx, int base) {
        try {
            String token = readString(base + ShmemLayout.SLOT_SEARCH_TOKEN, ShmemLayout.STRING_FIELD_LEN);
            SearchResult result = pendingSearches.get(token);
            if (result == null) {
                setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
                return;
            }
            boolean complete = result.complete();
            if (complete) pendingSearches.remove(token);
            byte[] json = searchResultToJson(result);
            long resOff = computeSlotArenaOffset(slotIdx);
            writeArena(resOff, json);
            mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
            mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, json.length);
            mem.put(base + ShmemLayout.SLOT_RESULT_BOOL, (byte)(complete ? 1 : 0));
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private byte[] searchResultToJson(SearchResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"complete\":").append(result.complete());
        if (result.searchToken() != null) sb.append(",\"searchToken\":\"").append(result.searchToken()).append('"');
        sb.append(",\"rows\":[");
        boolean first = true;
        for (ssg.mdb.api.RowResult row : result.rows()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"fragmentId\":").append(row.fragmentId())
              .append(",\"rowIndex\":").append(row.rowIndex()).append('}');
        }
        sb.append("]}");
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private void handleDelete(int slotIdx, int base) {
        try {
            store.delete(readFragmentId(base));
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleExists(int slotIdx, int base) {
        try {
            boolean exists = store.exists(readFragmentId(base));
            mem.put(base + ShmemLayout.SLOT_RESULT_BOOL, (byte)(exists ? 1 : 0));
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleVacuum(int slotIdx, int base) {
        try {
            String snapshot  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
            String namespace = readString(base + ShmemLayout.SLOT_NAMESPACE, ShmemLayout.STRING_FIELD_LEN);
            String table     = readString(base + ShmemLayout.SLOT_TABLE, ShmemLayout.STRING_FIELD_LEN);
            int scopeOrd     = mem.getInt(base + ShmemLayout.SLOT_VACUUM_SCOPE);
            VacuumScope scope = VacuumScope.values()[Math.min(scopeOrd, VacuumScope.values().length - 1)];

            VacuumRequest req;
            if (scope == VacuumScope.DB) {
                req = VacuumRequest.db(snapshot);
            } else if (scope == VacuumScope.NAMESPACE) {
                req = VacuumRequest.namespace(snapshot, namespace);
            } else {
                req = VacuumRequest.table(snapshot, namespace, table);
            }

            VacuumResult result = fileStore.vacuum(req);
            // Serialize result as JSON
            String json = "{\"tablesProcessed\":" + result.tablesProcessed()
                + ",\"fragmentsBefore\":" + result.fragmentsBefore()
                + ",\"fragmentsAfter\":" + result.fragmentsAfter()
                + ",\"rowsBefore\":" + result.rowsBefore()
                + ",\"rowsAfter\":" + result.rowsAfter()
                + ",\"referencesUpdated\":" + result.referencesUpdated()
                + ",\"rowsDeletedCascade\":" + result.rowsDeletedCascade()
                + ",\"durationMs\":" + result.durationMs() + "}";
            byte[] jsonBytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            long resOff = computeSlotArenaOffset(slotIdx);
            writeArena(resOff, jsonBytes);
            mem.putLong(base + ShmemLayout.SLOT_DATA_OFFSET, resOff);
            mem.putLong(base + ShmemLayout.SLOT_DATA_SIZE, jsonBytes.length);
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    private void handleDrop(int slotIdx, int base, boolean dropSchema) {
        try {
            String snapshot  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
            String namespace = readString(base + ShmemLayout.SLOT_NAMESPACE, ShmemLayout.STRING_FIELD_LEN);
            String table     = readString(base + ShmemLayout.SLOT_TABLE, ShmemLayout.STRING_FIELD_LEN);

            DropRequest req = new DropRequest(snapshot, namespace, table, dropSchema);
            fileStore.drop(req);
            setSlotStatus(slotIdx, ShmemLayout.STATUS_DONE);
        } catch (ReferentialIntegrityException e) {
            mem.putInt(base + ShmemLayout.SLOT_ERROR_CODE, 20);
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        } catch (Exception e) {
            setSlotStatus(slotIdx, ShmemLayout.STATUS_ERROR);
        }
    }

    // ── Memory helpers ────────────────────────────────────────────────────────

    private FragmentId readFragmentId(int base) {
        String snapshot  = readString(base + ShmemLayout.SLOT_SNAPSHOT, ShmemLayout.STRING_FIELD_LEN);
        String namespace = readString(base + ShmemLayout.SLOT_NAMESPACE, ShmemLayout.STRING_FIELD_LEN);
        String table     = readString(base + ShmemLayout.SLOT_TABLE, ShmemLayout.STRING_FIELD_LEN);
        String column    = readString(base + ShmemLayout.SLOT_COLUMN, ShmemLayout.STRING_FIELD_LEN);
        long fragId      = mem.getLong(base + ShmemLayout.SLOT_FRAGMENT_ID);
        return new FragmentId(snapshot, namespace, table, column, fragId);
    }

    private String readString(int pos, int maxLen) {
        byte[] bytes = new byte[maxLen];
        for (int i = 0; i < maxLen; i++) {
            byte b = mem.get(pos + i);
            if (b == 0) return new String(bytes, 0, i, StandardCharsets.UTF_8);
            bytes[i] = b;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private byte[] readArena(long offset, int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) data[i] = mem.get((int)(offset + i));
        return data;
    }

    private void writeArena(long offset, byte[] data) {
        for (int i = 0; i < data.length; i++) mem.put((int)(offset + i), data[i]);
    }

    private long computeSlotArenaOffset(int slotIdx) {
        long arenaOffset = mem.getLong(ShmemLayout.HEADER_ARENA_OFFSET);
        long perSlot = cfg.arenaSize() / cfg.commandSlots();
        return arenaOffset + (long) slotIdx * perSlot;
    }

    private long shmemTotalSize() {
        long arenaOffset = (long) ShmemLayout.HEADER_SIZE + (long) cfg.commandSlots() * ShmemLayout.SLOT_SIZE;
        return arenaOffset + cfg.arenaSize();
    }
}
