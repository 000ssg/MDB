package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.ipc.SocketProtocol;
import ssg.mdb.shmem.ShmemLayout;

import java.util.Arrays;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Pure Java TCP server. Accepts connections and serves fragment operations
 * using the same wire format as the C++ socket_server.
 *
 * <p>One thread per connection (blocking I/O). Suitable for moderate concurrency.
 */
public class JavaTcpServer implements Closeable {

    private final int requestedPort;
    private final FragmentStore store;
    private final FileFragmentStore fileStore;  // for search; may be null
    private final JavaTxHandler txHandler;    // null if no tx support
    private final CompressionMode compressionMode;

    /** Pending async search results shared across all connections: token -> SearchResult */
    private final ConcurrentHashMap<String, SearchResult> pendingSearches = new ConcurrentHashMap<>();

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private final ExecutorService connectionHandlers = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "mdb-tcp-handler");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean running;

    public JavaTcpServer(int port, FragmentStore store) {
        this(port, store, null, null, CompressionMode.SERVER_SIDE);
    }

    public JavaTcpServer(int port, FragmentStore store, JavaTxHandler txHandler, CompressionMode compressionMode) {
        this(port, store, null, txHandler, compressionMode);
    }

    public JavaTcpServer(int port, FragmentStore store, FileFragmentStore fileStore,
                          JavaTxHandler txHandler, CompressionMode compressionMode) {
        this.requestedPort = port;
        this.store = store;
        this.fileStore = fileStore;
        this.txHandler = txHandler;
        this.compressionMode = compressionMode;
    }

    /** Start listening. Binds immediately; announcements are printed to stdout. */
    public void start() throws IOException {
        serverSocket = new ServerSocket(requestedPort);
        running = true;
        int bound = serverSocket.getLocalPort();
        System.out.println("[mdb-java-server] TCP listening on port " + bound);
        acceptThread = new Thread(this::acceptLoop, "mdb-tcp-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public int boundPort() {
        return serverSocket == null ? -1 : serverSocket.getLocalPort();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                client.setTcpNoDelay(true);
                client.setSoTimeout(30_000);
                connectionHandlers.execute(() -> handleConnection(client));
            } catch (IOException e) {
                if (running) e.printStackTrace();
            }
        }
    }

    private void handleConnection(Socket client) {
        try (client) {
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            while (running) {
                ByteBuffer req;
                try { req = SocketProtocol.readResponseHeader(in); }
                catch (EOFException eof) { break; }

                int cmd = req.getInt(ShmemLayout.SLOT_COMMAND_TYPE);

                switch (cmd) {
                    case ShmemLayout.CMD_SAVE             -> handleSave(req, in, readId(req), out);
                    case ShmemLayout.CMD_LOAD             -> handleLoad(req, readId(req), out);
                    case ShmemLayout.CMD_DELETE           -> handleDelete(readId(req), out);
                    case ShmemLayout.CMD_EXISTS           -> handleExists(readId(req), out);
                    case ShmemLayout.CMD_COMMIT_TX        -> handleCommitTx(req, out);
                    case ShmemLayout.CMD_ROLLBACK_TX      -> handleRollbackTx(req, out);
                    case ShmemLayout.CMD_SEARCH_FRAGMENTS -> handleSearchFragments(req, in, out);
                    case ShmemLayout.CMD_CAPABILITIES     -> handleCapabilities(out);
                    case ShmemLayout.CMD_VALIDATE_TX      -> handleValidateTx(req, out);
                    case ShmemLayout.CMD_SEARCH_ROWS      -> handleSearchRows(req, in, out);
                    case ShmemLayout.CMD_SEARCH_POLL      -> handleSearchPoll(req, out);
                    case ShmemLayout.CMD_COMMIT_DELTA_TX  -> handleCommitDeltaTx(req, out);
                    case ShmemLayout.CMD_MATERIALIZE_SNAPSHOT -> handleMaterializeSnapshot(req, out);
                    case ShmemLayout.CMD_VACUUM           -> handleVacuum(req, out);
                    case ShmemLayout.CMD_DROP_TABLE_DATA  -> handleDrop(req, out, false);
                    case ShmemLayout.CMD_DROP_TABLE       -> handleDrop(req, out, true);
                    case ShmemLayout.CMD_SHUTDOWN         -> { running = false; writeDone(out); out.flush(); return; }
                    default                               -> { if (!handleExtendedCommand(cmd, client, in, out)) writeError(out, 99); }
                }
                out.flush();
            }
        } catch (IOException ignored) {}
    }

    /**
     * Extension hook for subclasses to handle non-standard command codes.
     *
     * <p>Called from the main command switch when no built-in handler matches.
     * Returning {@code false} causes the server to respond with error code 99 (unknown command).
     *
     * <p>Distributed commands (20–29: CMD_PUSH_DELTA, CMD_COMMIT_DISTRIBUTED, CMD_PREPARE_TX,
     * CMD_COMMIT_PREPARED, CMD_ABORT_PREPARED, CMD_VACUUM_NOTIFY, CMD_NODE_READY,
     * CMD_SYNC_SNAPSHOT, CMD_HEARTBEAT, CMD_SYNC_NOTIFY) are explicitly rejected with error
     * code 99 and the message {@code "DISTRIBUTED_COMMANDS_USE_COORD_PORT"} so that clients
     * receive a clear diagnostic rather than a generic unknown-command error.
     *
     * @param cmd    the command code
     * @param client the client socket
     * @param in     client input stream
     * @param out    client output stream
     * @return {@code true} if the command was handled; {@code false} to fall through to default error
     * @throws IOException on I/O error
     */
    protected boolean handleExtendedCommand(int cmd, Socket client,
                                             InputStream in, OutputStream out) throws IOException {
        // Distributed protocol commands 20–29 must be sent to the coordination port,
        // not the regular data port.  Return a specific error so callers get a clear
        // diagnostic instead of a generic "unknown command".
        if (cmd >= 20 && cmd <= 29) {
            writeDistributedCommandError(out);
            return true;
        }
        return false;
    }

    private void writeDistributedCommandError(OutputStream out) throws IOException {
        // Error code 99 with a fixed ASCII message "DISTRIBUTED_COMMANDS_USE_COORD_PORT"
        byte[] msg = "DISTRIBUTED_COMMANDS_USE_COORD_PORT"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE + msg.length];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(resp).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_ERROR);
        buf.putInt(ShmemLayout.SLOT_ERROR_CODE, 99);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, msg.length);
        System.arraycopy(msg, 0, resp, SocketProtocol.HEADER_SIZE, msg.length);
        out.write(resp);
    }

    private void handleSave(ByteBuffer req, InputStream in, FragmentId id, OutputStream out) throws IOException {
        int dataSize = (int) req.getLong(ShmemLayout.SLOT_DATA_SIZE);
        int algCode  = req.getInt(ShmemLayout.SLOT_ALGORITHM);
        byte[] data = dataSize > 0 ? in.readNBytes(dataSize) : new byte[0];
        try {
            if (compressionMode == CompressionMode.CLIENT_SIDE) {
                // CLIENT_SIDE SAVE: client pre-compressed; store as-is.
            } else {
                ssg.mdb.api.CompressionCodec codec = CompressionHelper.codecForAlgCode(algCode);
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
            writeDone(out);
        } catch (MdbException e) { writeError(out, 1); }
    }

    private void handleLoad(ByteBuffer req, FragmentId id, OutputStream out) throws IOException {
        int algCode = req.getInt(ShmemLayout.SLOT_ALGORITHM);
        try {
            Fragment f = store.load(id);
            if (f == null) {
                byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
                ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                // SLOT_DATA_SIZE is already 0 (zeroed array)
                out.write(resp);
                return;
            }
            byte[] data = f.data();
            int origSize = data.length;
            if (compressionMode == CompressionMode.CLIENT_SIDE) {
                // CLIENT_SIDE LOAD: return stored bytes as-is.
            } else {
                ssg.mdb.api.CompressionCodec codec = CompressionHelper.codecForAlgCode(algCode);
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
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE + data.length];
            ByteBuffer buf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
            buf.putLong(ShmemLayout.SLOT_DATA_SIZE, data.length);
            buf.putLong(ShmemLayout.SLOT_ORIGINAL_SIZE, origSize);
            System.arraycopy(data, 0, resp, SocketProtocol.HEADER_SIZE, data.length);
            out.write(resp);
        } catch (MdbException e) { writeError(out, 1); }
    }

    private void handleCommitTx(ByteBuffer req, OutputStream out) throws IOException {
        if (txHandler == null) { writeError(out, 99); return; }
        String txSnap = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String target = readString(req, ShmemLayout.SLOT_TX_TARGET);
        int rc = txHandler.commitTx(txSnap, target);
        if (rc == -1) {
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
            ByteBuffer buf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_ERROR);
            buf.putInt(ShmemLayout.SLOT_ERROR_CODE, 1);
            out.write(resp);
        } else if (rc < 0) {
            writeError(out, 2);
        } else {
            writeDone(out);
        }
    }

    private void handleRollbackTx(ByteBuffer req, OutputStream out) throws IOException {
        if (txHandler == null) { writeDone(out); return; }
        String txSnap = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        txHandler.rollbackTx(txSnap);
        writeDone(out);
    }

    private void handleDelete(FragmentId id, OutputStream out) throws IOException {
        try { store.delete(id); writeDone(out); }
        catch (MdbException e) { writeError(out, 1); }
    }

    private void handleExists(FragmentId id, OutputStream out) throws IOException {
        try {
            boolean exists = store.exists(id);
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
            ByteBuffer buf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
            buf.put(ShmemLayout.SLOT_RESULT_BOOL, (byte)(exists ? 1 : 0));
            out.write(resp);
        } catch (MdbException e) { writeError(out, 1); }
    }

    private void handleSearchFragments(ByteBuffer req, InputStream in, OutputStream out) throws IOException {
        if (fileStore == null) { writeError(out, 99); return; }
        int dataSize  = (int) req.getLong(ShmemLayout.SLOT_DATA_SIZE);
        int opOrd     = req.getInt(ShmemLayout.SLOT_SEARCH_OP);
        int v1Size    = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE1_SIZE);
        int v2Size    = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE2_SIZE);
        int colsLen   = req.getInt(ShmemLayout.SLOT_SEARCH_COLUMNS_LEN);
        String snap   = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String ns     = readString(req, ShmemLayout.SLOT_NAMESPACE);
        String table  = readString(req, ShmemLayout.SLOT_TABLE);
        byte[] arena  = dataSize > 0 ? in.readNBytes(dataSize) : new byte[0];
        try {
            java.util.List<String> columns = new java.util.ArrayList<>();
            int pos = 0;
            while (pos < colsLen) {
                int start = pos;
                while (pos < colsLen && arena[pos] != 0) pos++;
                if (pos > start) columns.add(new String(arena, start, pos - start, java.nio.charset.StandardCharsets.UTF_8));
                pos++;
            }
            byte[] v1 = java.util.Arrays.copyOfRange(arena, colsLen, colsLen + v1Size);
            byte[] v2 = v2Size > 0 ? java.util.Arrays.copyOfRange(arena, colsLen + v1Size, colsLen + v1Size + v2Size) : null;
            ssg.mdb.api.FragmentSearchOp op = ssg.mdb.api.FragmentSearchOp.values()[
                Math.min(opOrd, ssg.mdb.api.FragmentSearchOp.values().length - 1)];
            ssg.mdb.api.FragmentSearchRequest searchReq = new ssg.mdb.api.FragmentSearchRequest(
                snap, ns, table, columns, op, v1, v2);
            java.util.List<Long> ids = fileStore.searchFragments(searchReq);
            byte[] resultBytes = new byte[ids.size() * 8];
            java.nio.ByteBuffer rb = java.nio.ByteBuffer.wrap(resultBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (long id : ids) rb.putLong(id);
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE + resultBytes.length];
            java.nio.ByteBuffer rbuf = java.nio.ByteBuffer.wrap(resp).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            rbuf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
            rbuf.putLong(ShmemLayout.SLOT_DATA_SIZE, resultBytes.length);
            System.arraycopy(resultBytes, 0, resp, SocketProtocol.HEADER_SIZE, resultBytes.length);
            out.write(resp);
        } catch (MdbException e) { writeError(out, 1); }
    }

    private void handleSearchRows(ByteBuffer req, InputStream in, OutputStream out) throws IOException {
        if (fileStore == null) { writeError(out, 99); return; }
        int dataSize  = (int) req.getLong(ShmemLayout.SLOT_DATA_SIZE);
        int opOrd     = req.getInt(ShmemLayout.SLOT_SEARCH_OP);
        int v1Size    = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE1_SIZE);
        int v2Size    = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE2_SIZE);
        int colsLen   = req.getInt(ShmemLayout.SLOT_SEARCH_COLUMNS_LEN);
        boolean asyncReq = req.get(ShmemLayout.SLOT_RESULT_BOOL) != 0;
        String snap   = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String ns     = readString(req, ShmemLayout.SLOT_NAMESPACE);
        String table  = readString(req, ShmemLayout.SLOT_TABLE);
        byte[] arena  = dataSize > 0 ? in.readNBytes(dataSize) : new byte[0];
        try {
            java.util.List<String> columns = new java.util.ArrayList<>();
            int pos = 0;
            while (pos < colsLen && pos < arena.length) {
                int start = pos;
                while (pos < colsLen && pos < arena.length && arena[pos] != 0) pos++;
                if (pos > start) columns.add(new String(arena, start, pos - start, java.nio.charset.StandardCharsets.UTF_8));
                pos++;
            }
            byte[] v1 = v1Size > 0 ? java.util.Arrays.copyOfRange(arena, colsLen, colsLen + v1Size) : new byte[0];
            byte[] v2 = v2Size > 0 ? java.util.Arrays.copyOfRange(arena, colsLen + v1Size, colsLen + v1Size + v2Size) : null;
            // result columns follow v2
            java.util.List<String> resultCols = new java.util.ArrayList<>();
            int rcPos = colsLen + v1Size + v2Size;
            while (rcPos < arena.length) {
                int start = rcPos;
                while (rcPos < arena.length && arena[rcPos] != 0) rcPos++;
                if (rcPos > start) resultCols.add(new String(arena, start, rcPos - start, java.nio.charset.StandardCharsets.UTF_8));
                rcPos++;
            }
            ssg.mdb.api.FragmentSearchOp op = ssg.mdb.api.FragmentSearchOp.values()[
                Math.min(opOrd, ssg.mdb.api.FragmentSearchOp.values().length - 1)];
            ssg.mdb.api.FragmentSearchRequest searchReq = new ssg.mdb.api.FragmentSearchRequest(
                snap, ns, table, columns, op, v1.length > 0 ? v1 : new byte[0], v2,
                resultCols.isEmpty() ? null : resultCols, asyncReq);

            if (asyncReq) {
                // Async: issue token immediately, run search in background
                String token = java.util.UUID.randomUUID().toString();
                pendingSearches.put(token, SearchResult.asyncPending(token));
                connectionHandlers.submit(() -> {
                    try {
                        SearchResult result = fileStore.searchRows(searchReq);
                        pendingSearches.put(token, result);
                    } catch (Exception e) {
                        pendingSearches.put(token, SearchResult.done(java.util.List.of()));
                    }
                });
                byte[] tokenBytes = token.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] resp = new byte[SocketProtocol.HEADER_SIZE + tokenBytes.length];
                java.nio.ByteBuffer buf2 = java.nio.ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                buf2.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                buf2.putLong(ShmemLayout.SLOT_DATA_SIZE, tokenBytes.length);
                buf2.put(ShmemLayout.SLOT_RESULT_BOOL, (byte) 0); // not complete
                System.arraycopy(tokenBytes, 0, resp, SocketProtocol.HEADER_SIZE, tokenBytes.length);
                out.write(resp);
            } else {
                SearchResult result = fileStore.searchRows(searchReq);
                String json = searchResultToJson(result);
                byte[] jsonBytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] resp = new byte[SocketProtocol.HEADER_SIZE + jsonBytes.length];
                java.nio.ByteBuffer buf2 = java.nio.ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                buf2.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                buf2.putLong(ShmemLayout.SLOT_DATA_SIZE, jsonBytes.length);
                buf2.put(ShmemLayout.SLOT_RESULT_BOOL, (byte) 1); // complete
                System.arraycopy(jsonBytes, 0, resp, SocketProtocol.HEADER_SIZE, jsonBytes.length);
                out.write(resp);
            }
        } catch (MdbException e) { writeError(out, 1); }
    }

    private void handleSearchPoll(ByteBuffer req, OutputStream out) throws IOException {
        if (fileStore == null) { writeError(out, 99); return; }
        String token = readString(req, ShmemLayout.SLOT_SEARCH_TOKEN);
        SearchResult result = pendingSearches.get(token);
        if (result == null) { writeError(out, 4); return; }
        boolean complete = result.complete();
        if (complete) pendingSearches.remove(token);
        String json = searchResultToJson(result);
        byte[] jsonBytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE + jsonBytes.length];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, jsonBytes.length);
        buf.put(ShmemLayout.SLOT_RESULT_BOOL, (byte)(complete ? 1 : 0));
        System.arraycopy(jsonBytes, 0, resp, SocketProtocol.HEADER_SIZE, jsonBytes.length);
        out.write(resp);
    }

    private String searchResultToJson(SearchResult result) {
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
        return sb.toString();
    }

    private void handleCommitDeltaTx(ByteBuffer req, OutputStream out) throws IOException {
        if (txHandler == null) { writeError(out, 99); return; }
        String txSnap = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String target = readString(req, ShmemLayout.SLOT_TX_TARGET);
        String deltaName = txHandler.commitDeltaTx(txSnap, target);
        if (deltaName == null) {
            writeError(out, 2);
        } else {
            byte[] nameBytes = deltaName.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE + nameBytes.length];
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
            buf.putLong(ShmemLayout.SLOT_DATA_SIZE, nameBytes.length);
            System.arraycopy(nameBytes, 0, resp, SocketProtocol.HEADER_SIZE, nameBytes.length);
            out.write(resp);
        }
    }

    private void handleMaterializeSnapshot(ByteBuffer req, OutputStream out) throws IOException {
        String source = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String target = readString(req, ShmemLayout.SLOT_TX_TARGET);
        if (fileStore == null) { writeError(out, 99); return; }
        try {
            fileStore.materializeSnapshot(source, target);
            writeDone(out);
        } catch (MdbException e) { writeError(out, 2); }
    }

    private void handleCapabilities(OutputStream out) throws IOException {
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE + 4];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(resp).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, 4);
        buf.putInt(SocketProtocol.HEADER_SIZE, ShmemLayout.CAP_STRUCTURED | ShmemLayout.CAP_DATA_TYPES);
        out.write(resp);
    }

    private void handleValidateTx(ByteBuffer req, OutputStream out) throws IOException {
        if (txHandler == null) { writeError(out, 99); return; }
        String txSnap = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String target = readString(req, ShmemLayout.SLOT_TX_TARGET);
        ValidationReport report = txHandler.validateTx(txSnap, target);
        byte[] json = validationReportToJson(report);
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE + json.length];
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(resp).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, report.passed() ? ShmemLayout.STATUS_DONE : ShmemLayout.STATUS_ERROR);
        if (!report.passed()) buf.putInt(ShmemLayout.SLOT_ERROR_CODE, 10);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, json.length);
        System.arraycopy(json, 0, resp, SocketProtocol.HEADER_SIZE, json.length);
        out.write(resp);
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

    private void handleVacuum(ByteBuffer req, OutputStream out) throws IOException {
        FileFragmentStore fs = fileStore;
        if (fs == null) { writeError(out, 99); return; }
        String snapshot  = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String namespace = readString(req, ShmemLayout.SLOT_NAMESPACE);
        String table     = readString(req, ShmemLayout.SLOT_TABLE);
        int scopeOrd     = req.getInt(ShmemLayout.SLOT_VACUUM_SCOPE);
        VacuumScope scope = VacuumScope.values()[Math.min(scopeOrd, VacuumScope.values().length - 1)];
        VacuumRequest vacReq;
        if (scope == VacuumScope.DB) vacReq = VacuumRequest.db(snapshot);
        else if (scope == VacuumScope.NAMESPACE) vacReq = VacuumRequest.namespace(snapshot, namespace);
        else vacReq = VacuumRequest.table(snapshot, namespace, table);
        try {
            VacuumResult result = fs.vacuum(vacReq);
            String json = "{\"tablesProcessed\":" + result.tablesProcessed()
                + ",\"fragmentsBefore\":" + result.fragmentsBefore()
                + ",\"fragmentsAfter\":" + result.fragmentsAfter()
                + ",\"durationMs\":" + result.durationMs() + "}";
            byte[] jsonBytes = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE + jsonBytes.length];
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(resp).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
            buf.putLong(ShmemLayout.SLOT_DATA_SIZE, jsonBytes.length);
            System.arraycopy(jsonBytes, 0, resp, SocketProtocol.HEADER_SIZE, jsonBytes.length);
            out.write(resp);
        } catch (MdbException e) { writeError(out, 2); }
    }

    private void handleDrop(ByteBuffer req, OutputStream out, boolean dropSchema) throws IOException {
        FileFragmentStore fs = fileStore;
        if (fs == null) { writeError(out, 99); return; }
        String snapshot  = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String namespace = readString(req, ShmemLayout.SLOT_NAMESPACE);
        String table     = readString(req, ShmemLayout.SLOT_TABLE);
        try {
            fs.drop(new DropRequest(snapshot, namespace, table, dropSchema));
            writeDone(out);
        } catch (ReferentialIntegrityException e) {
            writeError(out, 20);
        } catch (MdbException e) { writeError(out, 2); }
    }

    private void writeDone(OutputStream out) throws IOException {
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
        ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
        out.write(resp);
    }

    private void writeError(OutputStream out, int code) throws IOException {
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_ERROR);
        buf.putInt(ShmemLayout.SLOT_ERROR_CODE, code);
        out.write(resp);
    }

    private static FragmentId readId(ByteBuffer req) {
        String snap  = readString(req, ShmemLayout.SLOT_SNAPSHOT);
        String ns    = readString(req, ShmemLayout.SLOT_NAMESPACE);
        String tbl   = readString(req, ShmemLayout.SLOT_TABLE);
        String col   = readString(req, ShmemLayout.SLOT_COLUMN);
        long fragId  = req.getLong(ShmemLayout.SLOT_FRAGMENT_ID);
        return new FragmentId(snap, ns, tbl, col, fragId);
    }

    private static String readString(ByteBuffer buf, int offset) {
        byte[] bytes = new byte[ShmemLayout.STRING_FIELD_LEN];
        for (int i = 0; i < bytes.length; i++) {
            byte b = buf.get(offset + i);
            if (b == 0) return new String(bytes, 0, i, java.nio.charset.StandardCharsets.UTF_8);
            bytes[i] = b;
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
        connectionHandlers.shutdown();
        try { connectionHandlers.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
