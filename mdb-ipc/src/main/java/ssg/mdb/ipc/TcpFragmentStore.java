package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.compression.CompressionCodecFactory;
import ssg.mdb.shmem.ShmemLayout;
import java.util.Map;

import java.util.List;
import ssg.mdb.tx.ConflictException;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * FragmentStore backed by a TCP connection pool to the C++ mdb-server.
 * Thread-safe: each operation acquires a connection from the pool.
 *
 * For CLIENT_SIDE compression: data is compressed before sending and
 * decompressed after receiving, keeping C++ as a pure byte-store.
 */
public class TcpFragmentStore implements FragmentStore {

    private final String host;
    private final int port;
    private final int poolSize;
    private final MdbConfig config;
    private final CompressionCodec codec;

    private final Deque<Socket> pool;
    private final Object poolLock = new Object();
    private volatile boolean serverSupportsStructured = false;

    public TcpFragmentStore(String host, int port, int poolSize, MdbConfig config) throws MdbException {
        this.host = host;
        this.port = port;
        this.poolSize = poolSize;
        this.config = config;
        this.codec = (config.compressionMode() == CompressionMode.CLIENT_SIDE)
                ? CompressionCodecFactory.forAlgorithm(config.algorithm()) : null;
        this.pool = new ArrayDeque<>(poolSize);
        for (int i = 0; i < poolSize; i++) {
            pool.push(connect());
        }
        // Probe server capabilities
        probeCapabilities();
    }

    private void probeCapabilities() {
        Socket s = null;
        try {
            s = acquire();
            SocketProtocol.writeCapabilitiesRequest(s.getOutputStream());
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            long size = resp.getLong(ShmemLayout.SLOT_DATA_SIZE);
            if (size >= 4) {
                byte[] payload = s.getInputStream().readNBytes(4);
                int caps = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
                serverSupportsStructured = (caps & ShmemLayout.CAP_STRUCTURED) != 0;
            }
            release(s);
        } catch (Exception ignored) {
            // If the server doesn't understand CMD_CAPABILITIES, it returns an error — treat as no structured support
            if (s != null) try { s.close(); } catch (IOException e2) {}
        }
    }

    private Socket connect() throws MdbException {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setTcpNoDelay(true);
            s.setSoTimeout(30_000);
            return s;
        } catch (IOException e) {
            throw new MdbException("Cannot connect to mdb-server at " + host + ":" + port, e);
        }
    }

    private Socket acquire() throws MdbException {
        synchronized (poolLock) {
            if (!pool.isEmpty()) return pool.pop();
        }
        return connect();
    }

    private void release(Socket s) {
        if (s == null || s.isClosed()) return;
        synchronized (poolLock) {
            if (pool.size() < poolSize) { pool.push(s); return; }
        }
        try { s.close(); } catch (IOException ignored) {}
    }

    @Override
    public void save(Fragment fragment) throws MdbException {
        if (fragment.isStructured() && !serverSupportsStructured) {
            throw new UnsupportedOperationException("Server does not support structured fragments");
        }
        byte[] data;
        if (fragment.isStructured()) {
            data = StructuredPayload.encode(fragment.meta(), fragment.data());
        } else {
            data = fragment.data();
            if (config.compressionMode() == CompressionMode.CLIENT_SIDE) data = codec.compress(data);
        }
        Socket s = acquire();
        try {
            SocketProtocol.writeSaveRequest(s.getOutputStream(), fragment.id(), data, config.algorithm().ordinal());
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP save failed: " + e.getMessage(), e);
        }
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        Socket s = acquire();
        try {
            SocketProtocol.writeLoadRequest(s.getOutputStream(), id, config.algorithm().ordinal());
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            byte[] data = SocketProtocol.readResponsePayload(s.getInputStream(), resp);
            release(s);
            if (data == null) return null;
            if (StructuredPayload.isStructured(data)) {
                Object[] parts = StructuredPayload.decode(data);
                return Fragment.structured(id, (byte[]) parts[1], (StructuredFragmentMeta) parts[0]);
            }
            if (config.compressionMode() == CompressionMode.CLIENT_SIDE) {
                data = codec.decompress(data, (int) resp.getLong(ShmemLayout.SLOT_ORIGINAL_SIZE));
            }
            return Fragment.uncompressed(id, data);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP load failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        Socket s = acquire();
        try {
            SocketProtocol.writeDeleteRequest(s.getOutputStream(), id);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP delete failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        Socket s = acquire();
        try {
            SocketProtocol.writeExistsRequest(s.getOutputStream(), id);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            boolean result = resp.get(ShmemLayout.SLOT_RESULT_BOOL) != 0;
            release(s);
            return result;
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP exists failed: " + e.getMessage(), e);
        }
    }

    @Override
    public List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        if (!serverSupportsStructured) throw new UnsupportedOperationException("Server does not support structured fragments");
        Socket s = acquire();
        try {
            SocketProtocol.writeSearchFragmentsRequest(s.getOutputStream(), req);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            byte[] payload = SocketProtocol.readResponsePayload(s.getInputStream(), resp);
            release(s);
            return SocketProtocol.decodeSearchResponse(payload);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP searchFragments failed: " + e.getMessage(), e);
        }
    }

    /** Commit a transaction server-side via TCP. */
    public void commitTx(String txSnapshot, String targetSnapshot) throws MdbException {
        Socket s = acquire();
        try {
            SocketProtocol.writeCommitTxRequest(s.getOutputStream(), txSnapshot, targetSnapshot);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatusForCommitTx(resp, txSnapshot);
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP commitTx failed: " + e.getMessage(), e);
        }
    }

    @Override
    public SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        Socket s = acquire();
        try {
            writeSearchRowsRequest(s.getOutputStream(), req);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            byte[] payload = SocketProtocol.readResponsePayload(s.getInputStream(), resp);
            release(s);
            if (payload == null) return SearchResult.done(java.util.List.of());
            return parseSearchResultJson(payload);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP searchRows failed: " + e.getMessage(), e);
        }
    }

    @Override
    public FragmentStore.RowLocation lookupByPrimaryKey(String snapshot, String namespace,
            String table, java.util.List<byte[]> keyValues) throws MdbException {
        if (keyValues == null || keyValues.isEmpty()) return null;
        int totalLen = keyValues.stream().mapToInt(b -> b.length).sum();
        byte[] compositeKey = new byte[totalLen];
        int off = 0;
        for (byte[] kv : keyValues) { System.arraycopy(kv, 0, compositeKey, off, kv.length); off += kv.length; }
        FragmentSearchRequest req = new FragmentSearchRequest(
            snapshot, namespace, table, java.util.List.of(),
            FragmentSearchOp.CONTAINING, compositeKey, null, null, false);
        SearchResult result = searchRows(req);
        if (result.rows().isEmpty()) return null;
        RowResult first = result.rows().get(0);
        return new FragmentStore.RowLocation(first.fragmentId(), first.rowIndex());
    }

    @Override
    public VacuumResult vacuum(VacuumRequest req) throws MdbException {
        Socket s = acquire();
        try {
            writeVacuumRequest(s.getOutputStream(), req);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            byte[] payload = SocketProtocol.readResponsePayload(s.getInputStream(), resp);
            release(s);
            if (payload == null) return new VacuumResult(0, 0, 0, 0, 0, 0, 0, 0);
            return parseVacuumResultJson(payload);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP vacuum failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void drop(DropRequest req) throws MdbException {
        Socket s = acquire();
        try {
            writeDropRequest(s.getOutputStream(), req);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            int status = resp.getInt(ShmemLayout.SLOT_STATUS);
            if (status == ShmemLayout.STATUS_ERROR) {
                int errCode = resp.getInt(ShmemLayout.SLOT_ERROR_CODE);
                // Check payload for error message
                byte[] payload = SocketProtocol.readResponsePayload(s.getInputStream(), resp);
                if (payload != null) {
                    String errMsg = new String(payload, java.nio.charset.StandardCharsets.UTF_8);
                    if (errMsg.contains("ReferentialIntegrityException")) {
                        try { s.close(); } catch (IOException ignored2) {}
                        throw new ReferentialIntegrityException(req.table(), java.util.Map.of());
                    }
                }
                try { s.close(); } catch (IOException ignored2) {}
                throw new MdbStorageException("TCP drop error code: " + errCode);
            }
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP drop failed: " + e.getMessage(), e);
        }
    }

    /** Commit a delta transaction server-side via TCP. */
    public void commitDeltaTx(String txSnapshot, String targetSnapshot) throws MdbException {
        Socket s = acquire();
        try {
            byte[] header = new byte[SocketProtocol.HEADER_SIZE];
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_COMMIT_DELTA_TX);
            writeString(buf, ShmemLayout.SLOT_SNAPSHOT, txSnapshot);
            writeString(buf, ShmemLayout.SLOT_TX_TARGET, targetSnapshot);
            s.getOutputStream().write(header);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            // Read any payload (delta name) but discard
            SocketProtocol.readResponsePayload(s.getInputStream(), resp);
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP commitDeltaTx failed: " + e.getMessage(), e);
        }
    }

    /** Materialize a delta snapshot via TCP. */
    public void materializeSnapshot(String source, String target) throws MdbException {
        Socket s = acquire();
        try {
            byte[] header = new byte[SocketProtocol.HEADER_SIZE];
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_MATERIALIZE_SNAPSHOT);
            writeString(buf, ShmemLayout.SLOT_SNAPSHOT, source);
            writeString(buf, ShmemLayout.SLOT_TX_TARGET, target);
            s.getOutputStream().write(header);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            SocketProtocol.readResponsePayload(s.getInputStream(), resp);
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP materializeSnapshot failed: " + e.getMessage(), e);
        }
    }

    /** Rollback a transaction server-side via TCP. */
    public void rollbackTx(String txSnapshot) throws MdbException {
        Socket s = acquire();
        try {
            SocketProtocol.writeRollbackTxRequest(s.getOutputStream(), txSnapshot);
            s.getOutputStream().flush();
            ByteBuffer resp = SocketProtocol.readResponseHeader(s.getInputStream());
            SocketProtocol.checkStatus(resp);
            release(s);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            throw new MdbStorageException("TCP rollbackTx failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (poolLock) {
            for (Socket s : pool) try { s.close(); } catch (IOException ignored) {}
            pool.clear();
        }
    }

    // ── Wire helpers ──────────────────────────────────────────────────────────

    private static void writeSearchRowsRequest(OutputStream out, FragmentSearchRequest req) throws IOException {
        byte[] searchColsBytes = encodeColumns(req.columns());
        byte[] v1 = req.value1() != null ? req.value1() : new byte[0];
        byte[] v2 = req.value2() != null ? req.value2() : new byte[0];
        byte[] resultColsBytes = req.resultColumns() != null ? encodeColumns(req.resultColumns()) : new byte[0];
        int totalArenaSize = searchColsBytes.length + v1.length + v2.length + resultColsBytes.length;
        byte[] header = new byte[SocketProtocol.HEADER_SIZE];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_SEARCH_ROWS);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, totalArenaSize);
        buf.putInt(ShmemLayout.SLOT_SEARCH_OP, req.op().ordinal());
        buf.putInt(ShmemLayout.SLOT_SEARCH_VALUE1_SIZE, v1.length);
        buf.putInt(ShmemLayout.SLOT_SEARCH_VALUE2_SIZE, v2.length);
        buf.putInt(ShmemLayout.SLOT_SEARCH_COLUMNS_LEN, searchColsBytes.length);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, req.snapshot() != null ? req.snapshot() : "");
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, req.namespace() != null ? req.namespace() : "");
        writeString(buf, ShmemLayout.SLOT_TABLE, req.table() != null ? req.table() : "");
        out.write(header);
        out.write(searchColsBytes);
        out.write(v1);
        out.write(v2);
        out.write(resultColsBytes);
    }

    private static void writeVacuumRequest(OutputStream out, VacuumRequest req) throws IOException {
        byte[] header = new byte[SocketProtocol.HEADER_SIZE];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_VACUUM);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, req.snapshot() != null ? req.snapshot() : "");
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, req.namespace() != null ? req.namespace() : "");
        String tbl = (req.tables() != null && !req.tables().isEmpty()) ? req.tables().get(0) : "";
        writeString(buf, ShmemLayout.SLOT_TABLE, tbl);
        buf.putInt(ShmemLayout.SLOT_VACUUM_SCOPE, req.scope().ordinal());
        out.write(header);
    }

    private static void writeDropRequest(OutputStream out, DropRequest req) throws IOException {
        byte[] header = new byte[SocketProtocol.HEADER_SIZE];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int cmd = req.dropSchema() ? ShmemLayout.CMD_DROP_TABLE : ShmemLayout.CMD_DROP_TABLE_DATA;
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, cmd);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, req.snapshot() != null ? req.snapshot() : "");
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, req.namespace() != null ? req.namespace() : "");
        writeString(buf, ShmemLayout.SLOT_TABLE, req.table() != null ? req.table() : "");
        out.write(header);
    }

    private static byte[] encodeColumns(java.util.List<String> columns) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        for (String col : columns) {
            bos.write(col.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            bos.write(0);
        }
        return bos.toByteArray();
    }

    private static void writeString(java.nio.ByteBuffer buf, int offset, String s) {
        byte[] bytes = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int len = Math.min(bytes.length, ShmemLayout.STRING_FIELD_LEN - 1);
        for (int i = 0; i < len; i++) buf.put(offset + i, bytes[i]);
        buf.put(offset + len, (byte) 0);
    }

    private static SearchResult parseSearchResultJson(byte[] bytes) {
        String json = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        java.util.List<RowResult> rows = new java.util.ArrayList<>();
        int rowsIdx = json.indexOf("\"rows\":[");
        if (rowsIdx < 0) return SearchResult.done(rows);
        int arrStart = json.indexOf('[', rowsIdx) + 1;
        int depth = 1, i = arrStart;
        while (i < json.length() && depth > 0) {
            char c = json.charAt(i);
            if (c == '[' || c == '{') depth++;
            else if (c == ']' || c == '}') depth--;
            i++;
        }
        String rowsStr = json.substring(arrStart, i - 1);
        int pos = 0;
        while (pos < rowsStr.length()) {
            int objStart = rowsStr.indexOf('{', pos);
            if (objStart < 0) break;
            int objDepth = 1, j = objStart + 1;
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
        return new VacuumResult(
            (int) parseLongField(json, "tablesProcessed"),
            parseLongField(json, "fragmentsBefore"),
            parseLongField(json, "fragmentsAfter"),
            parseLongField(json, "rowsBefore"),
            parseLongField(json, "rowsAfter"),
            parseLongField(json, "referencesUpdated"),
            parseLongField(json, "rowsDeletedCascade"),
            parseLongField(json, "durationMs"));
    }
}
