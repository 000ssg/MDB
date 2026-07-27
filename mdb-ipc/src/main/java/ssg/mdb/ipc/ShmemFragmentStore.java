package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.compression.CompressionCodecFactory;
import ssg.mdb.shmem.*;

import java.util.List;
import ssg.mdb.tx.ConflictException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.locks.LockSupport;

/**
 * {@link FragmentStore} that dispatches commands to the C++ daemon via shared memory IPC.
 *
 * <p>Protocol per operation:
 * <ol>
 *   <li>Acquire a free command slot.
 *   <li>Write command + fragment data into slot and data arena.
 *   <li>Set slot status to PENDING — C++ server picks it up.
 *   <li>Spin-wait until status is DONE or ERROR.
 *   <li>Read result and free the slot.
 * </ol>
 */
public class ShmemFragmentStore implements FragmentStore {

    private static final int POLL_INTERVAL_MS = 1;
    private static final int TIMEOUT_MS = 30_000;

    private final ShmemChannel channel;
    private final MdbConfig config;
    private final CompressionCodec codec;
    private final int slots;
    private final int slotRangeStart;
    private final int slotRangeCount;
    private final long arenaBaseOffset;
    private final long perSlotArenaSize;
    private final boolean[] slotInUse;
    private final Object slotLock = new Object();
    private final boolean serverSupportsStructured;

    public ShmemFragmentStore(ShmemChannel channel, MdbConfig config) throws MdbException {
        this(channel, config, 0, config.commandSlots());
    }

    /**
     * Create a ShmemFragmentStore that only uses slots in the range
     * [slotRangeStart, slotRangeStart + slotRangeCount).
     * Useful for partitioning slots across multiple Java clients sharing the same shmem segment.
     */
    public ShmemFragmentStore(ShmemChannel channel, MdbConfig config,
                              int slotRangeStart, int slotRangeCount) throws MdbException {
        if (slotRangeStart < 0 || slotRangeCount <= 0
                || slotRangeStart + slotRangeCount > config.commandSlots()) {
            throw new MdbException("Slot range [" + slotRangeStart + ", "
                    + (slotRangeStart + slotRangeCount) + ") exceeds config.commandSlots()="
                    + config.commandSlots());
        }
        this.channel = channel;
        this.config = config;
        this.slotRangeStart = slotRangeStart;
        this.slotRangeCount = slotRangeCount;
        this.slots = config.commandSlots();
        this.slotInUse = new boolean[slots];
        this.codec = (config.compressionMode() == CompressionMode.CLIENT_SIDE)
                ? CompressionCodecFactory.forAlgorithm(config.algorithm()) : null;
        ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        this.arenaBaseOffset = buf.getLong(ShmemLayout.HEADER_ARENA_OFFSET);
        long arenaSize = buf.getLong(ShmemLayout.HEADER_ARENA_SIZE);
        this.perSlotArenaSize = arenaSize / slots;

        this.serverSupportsStructured = buf.getInt(ShmemLayout.HEADER_STRUCTURED_SUPPORT) == 1;

        // Validate tx mode: client and server must not both try to manage transactions
        int serverTxMode = buf.getInt(ShmemLayout.HEADER_TX_MODE);
        if (serverTxMode == ShmemLayout.TX_MODE_SERVER
                && config.transactionMode() == ssg.mdb.api.TransactionMode.CLIENT_SIDE) {
            throw new ssg.mdb.api.TransactionModeConflictException(
                "Server has SERVER_SIDE transactions enabled; client may not use CLIENT_SIDE. " +
                "Use ShmemServerTransactionManager instead.");
        }
        if (serverTxMode == ShmemLayout.TX_MODE_CLIENT
                && config.transactionMode() == ssg.mdb.api.TransactionMode.SERVER_SIDE) {
            throw new ssg.mdb.api.TransactionModeConflictException(
                "Server expects CLIENT_SIDE transactions; client may not request SERVER_SIDE.");
        }
    }

    @Override
    public void save(Fragment fragment) throws MdbException {
        if (fragment.isStructured() && !serverSupportsStructured) {
            throw new UnsupportedOperationException("Server does not support structured fragments");
        }
        byte[] data;
        int originalSize;
        if (fragment.isStructured()) {
            // Encode structured: wire payload = structured header + raw data
            data = StructuredPayload.encode(fragment.meta(), fragment.data());
            originalSize = data.length;
        } else {
            data = fragment.data();
            originalSize = data.length;
            if (config.compressionMode() == CompressionMode.CLIENT_SIDE) {
                data = codec.compress(data);
            }
        }
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            long dataOffset = writeArena(buf, data, slotIdx);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.writeFragmentId(fragment.id());
            slot.setCommandType(CommandType.SAVE);
            slot.setDataOffset(dataOffset);
            slot.setDataSize(data.length);
            slot.setOriginalSize(originalSize);
            slot.setAlgorithmCode(config.algorithm().ordinal());
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.writeFragmentId(id);
            slot.setCommandType(CommandType.LOAD);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setAlgorithmCode(config.algorithm().ordinal());
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
            long size = slot.getDataSize();
            if (size == 0) return null;
            byte[] data = readArena(buf, slot.getDataOffset(), (int) size);
            if (StructuredPayload.isStructured(data)) {
                Object[] parts = StructuredPayload.decode(data);
                StructuredFragmentMeta meta = (StructuredFragmentMeta) parts[0];
                byte[] fragData = (byte[]) parts[1];
                return Fragment.structured(id, fragData, meta);
            }
            if (config.compressionMode() == CompressionMode.CLIENT_SIDE) {
                data = codec.decompress(data, (int) slot.getOriginalSize());
            }
            return Fragment.uncompressed(id, data);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.writeFragmentId(id);
            slot.setCommandType(CommandType.DELETE);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.writeFragmentId(id);
            slot.setCommandType(CommandType.EXISTS);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
            return slot.getResultBool();
        } finally {
            releaseSlot(slotIdx);
        }
    }

    /**
     * Send a COMMIT_TX command to the C++ server.
     * @throws ConflictException   if the server detects a version conflict (error code 1)
     * @throws MdbStorageException on any other error
     */
    public void commitTx(String txSnapshot, String targetSnapshot) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(txSnapshot);
            slot.setTxTarget(targetSnapshot);
            slot.setCommandType(CommandType.COMMIT_TX);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setStatus(SlotStatus.PENDING);
            waitForDoneOrConflict(slot, txSnapshot);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    /**
     * Send a ROLLBACK_TX command to the C++ server.
     */
    public void rollbackTx(String txSnapshot) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(txSnapshot);
            slot.setCommandType(CommandType.ROLLBACK_TX);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    @Override
    public List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        if (!serverSupportsStructured) {
            throw new UnsupportedOperationException("Server does not support structured fragments");
        }
        byte[] colsBytes = encodeColumns(req.columns());
        byte[] v1 = req.value1() != null ? req.value1() : new byte[0];
        byte[] v2 = req.value2() != null ? req.value2() : new byte[0];
        byte[] arena = new byte[colsBytes.length + v1.length + v2.length];
        System.arraycopy(colsBytes, 0, arena, 0, colsBytes.length);
        System.arraycopy(v1, 0, arena, colsBytes.length, v1.length);
        System.arraycopy(v2, 0, arena, colsBytes.length + v1.length, v2.length);

        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            long dataOffset = writeArena(buf, arena, slotIdx);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(req.snapshot());
            // reuse namespace/table fields
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_NAMESPACE), encodeFixedString(req.namespace(), ShmemLayout.STRING_FIELD_LEN));
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_TABLE), encodeFixedString(req.table(), ShmemLayout.STRING_FIELD_LEN));
            int slotBase = (int) ShmemLayout.slotOffset(slotIdx);
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_OP, req.op().ordinal());
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_VALUE1_SIZE, v1.length);
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_VALUE2_SIZE, v2.length);
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_COLUMNS_LEN, colsBytes.length);
            slot.setCommandType(CommandType.SEARCH_FRAGMENTS);
            slot.setDataOffset(dataOffset);
            slot.setDataSize(arena.length);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
            long size = slot.getDataSize();
            if (size <= 0) return List.of();
            byte[] resultBytes = readArena(buf, slot.getDataOffset(), (int) size);
            return SocketProtocol.decodeSearchResponse(resultBytes);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    private static byte[] encodeColumns(java.util.List<String> columns) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            for (String col : columns) {
                bos.write(col.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                bos.write(0);
            }
            return bos.toByteArray();
        } catch (java.io.IOException e) { return new byte[0]; }
    }

    private static byte[] encodeFixedString(String s, int len) {
        byte[] out = new byte[len];
        byte[] bytes = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, out, 0, Math.min(bytes.length, len - 1));
        return out;
    }

    @Override
    public SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        byte[] searchColsBytes = encodeColumns(req.columns());
        byte[] v1 = req.value1() != null ? req.value1() : new byte[0];
        byte[] v2 = req.value2() != null ? req.value2() : new byte[0];
        byte[] resultColsBytes = req.resultColumns() != null ? encodeColumns(req.resultColumns()) : new byte[0];
        byte[] arena = new byte[searchColsBytes.length + v1.length + v2.length + resultColsBytes.length];
        int pos = 0;
        System.arraycopy(searchColsBytes, 0, arena, pos, searchColsBytes.length); pos += searchColsBytes.length;
        System.arraycopy(v1, 0, arena, pos, v1.length); pos += v1.length;
        System.arraycopy(v2, 0, arena, pos, v2.length); pos += v2.length;
        System.arraycopy(resultColsBytes, 0, arena, pos, resultColsBytes.length);

        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            long dataOffset = writeArena(buf, arena, slotIdx);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(req.snapshot());
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_NAMESPACE),
                encodeFixedString(req.namespace(), ShmemLayout.STRING_FIELD_LEN));
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_TABLE),
                encodeFixedString(req.table(), ShmemLayout.STRING_FIELD_LEN));
            int slotBase = (int) ShmemLayout.slotOffset(slotIdx);
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_OP, req.op().ordinal());
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_VALUE1_SIZE, v1.length);
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_VALUE2_SIZE, v2.length);
            buf.putInt(slotBase + ShmemLayout.SLOT_SEARCH_COLUMNS_LEN, searchColsBytes.length);
            slot.setCommandType(CommandType.SEARCH_ROWS);
            slot.setDataOffset(dataOffset);
            slot.setDataSize(arena.length);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
            long size = slot.getDataSize();
            if (size <= 0) return SearchResult.done(java.util.List.of());
            byte[] resultBytes = readArena(buf, slot.getDataOffset(), (int) size);
            return parseSearchResultJson(resultBytes);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    @Override
    public FragmentStore.RowLocation lookupByPrimaryKey(String snapshot, String namespace,
            String table, java.util.List<byte[]> keyValues) throws MdbException {
        // Reuse searchRows with CONTAINING op on the first key column
        // The server handles PK lookup if a _pkindex.json is present.
        // We send a SEARCH_ROWS with snapshot/ns/table and no columns (use table's pk col)
        // For now, simulate via CONTAINING search on a composed key value.
        // If no key values, return null.
        if (keyValues == null || keyValues.isEmpty()) return null;
        // Build a single encoded key from all key values concatenated
        int totalLen = keyValues.stream().mapToInt(b -> b.length).sum();
        byte[] compositeKey = new byte[totalLen];
        int off = 0;
        for (byte[] kv : keyValues) {
            System.arraycopy(kv, 0, compositeKey, off, kv.length);
            off += kv.length;
        }
        // Use CONTAINING(compositeKey) search on empty columns list
        FragmentSearchRequest req = new FragmentSearchRequest(
            snapshot, namespace, table,
            java.util.List.of(), // server uses pk index
            FragmentSearchOp.CONTAINING, compositeKey, null,
            null, false);
        SearchResult result = searchRows(req);
        if (result.rows().isEmpty()) return null;
        RowResult first = result.rows().get(0);
        return new FragmentStore.RowLocation(first.fragmentId(), first.rowIndex());
    }

    @Override
    public VacuumResult vacuum(VacuumRequest req) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(req.snapshot() != null ? req.snapshot() : "");
            int slotBase = (int) ShmemLayout.slotOffset(slotIdx);
            // Encode namespace and table
            String ns = req.namespace() != null ? req.namespace() : "";
            String tbl = (req.tables() != null && !req.tables().isEmpty()) ? req.tables().get(0) : "";
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_NAMESPACE),
                encodeFixedString(ns, ShmemLayout.STRING_FIELD_LEN));
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_TABLE),
                encodeFixedString(tbl, ShmemLayout.STRING_FIELD_LEN));
            buf.putInt(slotBase + ShmemLayout.SLOT_VACUUM_SCOPE, req.scope().ordinal());
            slot.setCommandType(CommandType.VACUUM);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
            long size = slot.getDataSize();
            if (size <= 0) return new VacuumResult(0, 0, 0, 0, 0, 0, 0, 0);
            byte[] jsonBytes = readArena(buf, slot.getDataOffset(), (int) size);
            return parseVacuumResultJson(jsonBytes);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    @Override
    public void drop(DropRequest req) throws MdbException {
        CommandType cmdType = req.dropSchema() ? CommandType.DROP_TABLE : CommandType.DROP_TABLE_DATA;
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(req.snapshot() != null ? req.snapshot() : "");
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_NAMESPACE),
                encodeFixedString(req.namespace() != null ? req.namespace() : "", ShmemLayout.STRING_FIELD_LEN));
            buf.put((int)(ShmemLayout.slotOffset(slotIdx) + ShmemLayout.SLOT_TABLE),
                encodeFixedString(req.table() != null ? req.table() : "", ShmemLayout.STRING_FIELD_LEN));
            slot.setCommandType(cmdType);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setStatus(SlotStatus.PENDING);
            // Wait with error inspection
            long deadline = System.currentTimeMillis() + TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline) {
                SlotStatus status = slot.getStatus();
                if (status == SlotStatus.DONE) return;
                if (status == SlotStatus.ERROR) {
                    int errCode = slot.getErrorCode();
                    // Check arena for error message
                    long size = slot.getDataSize();
                    if (size > 0) {
                        byte[] errBytes = readArena(buf, slot.getDataOffset(), (int) Math.min(size, 512));
                        String errMsg = new String(errBytes, java.nio.charset.StandardCharsets.UTF_8).trim();
                        if (errMsg.contains("ReferentialIntegrityException")) {
                            throw new ReferentialIntegrityException(req.table(), java.util.Map.of());
                        }
                    }
                    throw new MdbStorageException("C++ drop error code: " + errCode);
                }
                java.util.concurrent.locks.LockSupport.parkNanos(200_000L);
                if (Thread.interrupted()) { Thread.currentThread().interrupt(); throw new MdbException("Interrupted"); }
            }
            throw new MdbException("Timeout waiting for C++ server drop response");
        } finally {
            releaseSlot(slotIdx);
        }
    }

    public void commitDeltaTx(String txSnapshot, String targetSnapshot) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(txSnapshot);
            slot.setTxTarget(targetSnapshot);
            slot.setCommandType(CommandType.COMMIT_DELTA_TX);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    public void materializeSnapshot(String source, String target) throws MdbException {
        int slotIdx = acquireSlot();
        try {
            ByteBuffer buf = channel.buffer().duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            CommandSlot slot = new CommandSlot(buf, slotIdx);
            slot.setSnapshot(source);
            slot.setTxTarget(target);
            slot.setCommandType(CommandType.MATERIALIZE_SNAPSHOT);
            slot.setDataOffset(0);
            slot.setDataSize(0);
            slot.setStatus(SlotStatus.PENDING);
            waitForDone(slot);
        } finally {
            releaseSlot(slotIdx);
        }
    }

    // ── JSON parsing helpers ─────────────────────────────────────────────────

    private static SearchResult parseSearchResultJson(byte[] bytes) {
        String json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        java.util.List<RowResult> rows = new java.util.ArrayList<>();
        // Simple JSON parse: find "rows":[...]
        int rowsIdx = json.indexOf("\"rows\":[");
        if (rowsIdx < 0) return SearchResult.done(rows);
        int arrStart = json.indexOf('[', rowsIdx) + 1;
        // Find matching ]
        int depth = 1, i = arrStart;
        while (i < json.length() && depth > 0) {
            char c = json.charAt(i);
            if (c == '[' || c == '{') depth++;
            else if (c == ']' || c == '}') depth--;
            i++;
        }
        String rowsStr = json.substring(arrStart, i - 1);
        // Parse each row object
        int pos = 0;
        while (pos < rowsStr.length()) {
            int objStart = rowsStr.indexOf('{', pos);
            if (objStart < 0) break;
            int objDepth = 1;
            int j = objStart + 1;
            while (j < rowsStr.length() && objDepth > 0) {
                char c = rowsStr.charAt(j);
                if (c == '{') objDepth++;
                else if (c == '}') objDepth--;
                j++;
            }
            String obj = rowsStr.substring(objStart, j);
            long fragId = parseLongField(obj, "fragmentId");
            long rowIdx = parseLongField(obj, "rowIndex");
            rows.add(new RowResult(fragId, rowIdx, java.util.Map.of()));
            pos = j;
        }
        return SearchResult.done(rows);
    }

    private static long parseLongField(String json, String field) {
        String key = "\"" + field + "\":";
        int idx = json.indexOf(key);
        if (idx < 0) return 0;
        int numStart = idx + key.length();
        while (numStart < json.length() && !Character.isDigit(json.charAt(numStart))
               && json.charAt(numStart) != '-') numStart++;
        int numEnd = numStart;
        if (numEnd < json.length() && json.charAt(numEnd) == '-') numEnd++;
        while (numEnd < json.length() && Character.isDigit(json.charAt(numEnd))) numEnd++;
        try { return Long.parseLong(json.substring(numStart, numEnd)); }
        catch (NumberFormatException e) { return 0; }
    }

    private static VacuumResult parseVacuumResultJson(byte[] bytes) {
        String json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        int tablesProcessed = (int) parseLongField(json, "tablesProcessed");
        long fragmentsBefore = parseLongField(json, "fragmentsBefore");
        long fragmentsAfter  = parseLongField(json, "fragmentsAfter");
        long rowsBefore      = parseLongField(json, "rowsBefore");
        long rowsAfter       = parseLongField(json, "rowsAfter");
        long refsUpdated     = parseLongField(json, "referencesUpdated");
        long cascade         = parseLongField(json, "rowsDeletedCascade");
        long durationMs      = parseLongField(json, "durationMs");
        return new VacuumResult(tablesProcessed, fragmentsBefore, fragmentsAfter,
            rowsBefore, rowsAfter, refsUpdated, cascade, durationMs);
    }

    @Override
    public void close() throws java.io.IOException {
        try { channel.close(); } catch (Exception e) { throw new java.io.IOException(e); }
    }

    private int acquireSlot() throws MdbException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            synchronized (slotLock) {
                for (int i = slotRangeStart; i < slotRangeStart + slotRangeCount; i++) {
                    if (!slotInUse[i]) { slotInUse[i] = true; return i; }
                }
            }
            try { Thread.sleep(POLL_INTERVAL_MS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new MdbException("Interrupted"); }
        }
        throw new MdbException("Timeout waiting for a free command slot");
    }

    private void releaseSlot(int idx) { synchronized (slotLock) { slotInUse[idx] = false; } }

    private void waitForDoneOrConflict(CommandSlot slot, String txSnapshot) throws MdbException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            SlotStatus status = slot.getStatus();
            if (status == SlotStatus.DONE) return;
            if (status == SlotStatus.ERROR) {
                int errCode = slot.getErrorCode();
                if (errCode == 1) throw new ConflictException(txSnapshot, "server-side conflict");
                throw new MdbStorageException("C++ commitTx error code: " + errCode);
            }
            LockSupport.parkNanos(200_000L);
            if (Thread.interrupted()) { Thread.currentThread().interrupt(); throw new MdbException("Interrupted"); }
        }
        throw new MdbException("Timeout waiting for C++ server commitTx response");
    }

    private void waitForDone(CommandSlot slot) throws MdbException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            SlotStatus status = slot.getStatus();
            if (status == SlotStatus.DONE) return;
            if (status == SlotStatus.ERROR) throw new MdbStorageException("C++ error code: " + slot.getErrorCode());
            LockSupport.parkNanos(200_000L);
            if (Thread.interrupted()) { Thread.currentThread().interrupt(); throw new MdbException("Interrupted"); }
        }
        throw new MdbException("Timeout waiting for C++ server response");
    }

    private long writeArena(ByteBuffer buf, byte[] data, int slotIdx) {
        long offset = arenaBaseOffset + (long) slotIdx * perSlotArenaSize;
        for (int i = 0; i < data.length; i++) buf.put((int)(offset + i), data[i]);
        return offset;
    }

    private byte[] readArena(ByteBuffer buf, long offset, int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) data[i] = buf.get((int)(offset + i));
        return data;
    }
}
