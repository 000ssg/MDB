package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.api.CompressionCodec;
import ssg.mdb.api.StructuredPayload;
import ssg.mdb.ipc.SocketProtocol;
import ssg.mdb.shmem.ShmemLayout;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Pure Java UDP server. Single-threaded datagram handler.
 *
 * <p>Same wire format as C++ UDP server. Not thread-safe; designed for single-thread use.
 */
public class JavaUdpServer implements Closeable {

    private static final int MAX_PACKET = 65535;

    private static final int UDP_SEARCH_CAP = 55 * 1024; // max JSON for search results in UDP

    private final int requestedPort;
    private final FragmentStore store;
    private final FileFragmentStore fileStore;   // for search/materialize; may be null
    private final JavaTxHandler txHandler;      // null if no tx support
    private final CompressionMode compressionMode;

    /** Pending async search results: token -> SearchResult */
    private final java.util.concurrent.ConcurrentHashMap<String, SearchResult> pendingSearches =
            new java.util.concurrent.ConcurrentHashMap<>();

    private DatagramSocket socket;
    private Thread workerThread;
    private volatile boolean running;

    public JavaUdpServer(int port, FragmentStore store) {
        this(port, store, null, null, CompressionMode.SERVER_SIDE);
    }

    public JavaUdpServer(int port, FragmentStore store, JavaTxHandler txHandler, CompressionMode compressionMode) {
        this(port, store, null, txHandler, compressionMode);
    }

    public JavaUdpServer(int port, FragmentStore store, FileFragmentStore fileStore,
                          JavaTxHandler txHandler, CompressionMode compressionMode) {
        this.requestedPort = port;
        this.store = store;
        this.fileStore = fileStore;
        this.txHandler = txHandler;
        this.compressionMode = compressionMode;
    }

    public void start() throws IOException {
        socket = new DatagramSocket(requestedPort);
        running = true;
        System.out.println("[mdb-java-server] UDP listening on port " + socket.getLocalPort());
        workerThread = new Thread(this::loop, "mdb-udp-worker");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    public int boundPort() { return socket == null ? -1 : socket.getLocalPort(); }

    private void loop() {
        byte[] buf = new byte[MAX_PACKET];
        while (running) {
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(pkt);
                byte[] resp = handlePacket(pkt.getData(), pkt.getLength());
                DatagramPacket out = new DatagramPacket(resp, resp.length, pkt.getAddress(), pkt.getPort());
                socket.send(out);
            } catch (SocketTimeoutException ignored) {
            } catch (IOException e) {
                if (running) e.printStackTrace();
            }
        }
    }

    private byte[] handlePacket(byte[] data, int len) {
        ByteBuffer req = ByteBuffer.wrap(data, 0, len).order(ByteOrder.LITTLE_ENDIAN);
        int cmd     = req.getInt(ShmemLayout.SLOT_COMMAND_TYPE);
        int algCode = req.getInt(ShmemLayout.SLOT_ALGORITHM);
        FragmentId id = readId(req);

        return switch (cmd) {
            case ShmemLayout.CMD_SAVE -> {
                int dataSize = (int) req.getLong(ShmemLayout.SLOT_DATA_SIZE);
                byte[] payload = new byte[dataSize];
                if (dataSize > 0) {
                    req.position(SocketProtocol.HEADER_SIZE);
                    req.get(payload);
                }
                try {
                    if (compressionMode != CompressionMode.CLIENT_SIDE) {
                        CompressionCodec codec = CompressionHelper.codecForAlgCode(algCode);
                        if (codec != null) {
                            StructuredPayload.SplitView split = StructuredPayload.split(payload);
                            if (split.structured()) {
                                byte[] compressed = CompressionHelper.serverCompress(split.data(), codec);
                                payload = split.reassemble(compressed);
                            } else {
                                payload = CompressionHelper.serverCompress(payload, codec);
                            }
                        }
                    }
                    store.save(Fragment.uncompressed(id, payload));
                    yield doneResponse();
                } catch (MdbException e) { yield errorResponse(1); }
            }
            case ShmemLayout.CMD_LOAD -> {
                try {
                    Fragment f = store.load(id);
                    yield loadResponse(f, algCode);
                } catch (MdbException e) { yield errorResponse(1); }
            }
            case ShmemLayout.CMD_DELETE -> {
                try { store.delete(id); yield doneResponse(); }
                catch (MdbException e) { yield errorResponse(1); }
            }
            case ShmemLayout.CMD_EXISTS -> {
                try {
                    boolean exists = store.exists(id);
                    byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
                    ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                    b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                    b.put(ShmemLayout.SLOT_RESULT_BOOL, (byte)(exists ? 1 : 0));
                    yield resp;
                } catch (MdbException e) { yield errorResponse(1); }
            }
            case ShmemLayout.CMD_COMMIT_TX -> {
                if (txHandler == null) yield errorResponse(99);
                String txSnap = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                String target = readStr(req, ShmemLayout.SLOT_TX_TARGET);
                int rc = txHandler.commitTx(txSnap, target);
                if (rc == -1) {
                    byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
                    ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                    b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_ERROR);
                    b.putInt(ShmemLayout.SLOT_ERROR_CODE, 1);
                    yield resp;
                } else if (rc < 0) {
                    yield errorResponse(2);
                } else {
                    yield doneResponse();
                }
            }
            case ShmemLayout.CMD_ROLLBACK_TX -> {
                if (txHandler != null) {
                    String txSnap = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                    txHandler.rollbackTx(txSnap);
                }
                yield doneResponse();
            }
            case ShmemLayout.CMD_CAPABILITIES -> {
                byte[] resp = new byte[SocketProtocol.HEADER_SIZE + 4];
                ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                b.putLong(ShmemLayout.SLOT_DATA_SIZE, 4);
                b.putInt(SocketProtocol.HEADER_SIZE, ShmemLayout.CAP_STRUCTURED | ShmemLayout.CAP_DATA_TYPES);
                yield resp;
            }
            case ShmemLayout.CMD_SEARCH_FRAGMENTS -> {
                if (fileStore == null) yield errorResponse(99);
                int dataSize2  = (int) req.getLong(ShmemLayout.SLOT_DATA_SIZE);
                int opOrd2     = req.getInt(ShmemLayout.SLOT_SEARCH_OP);
                int v1Size2    = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE1_SIZE);
                int v2Size2    = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE2_SIZE);
                int colsLen2   = req.getInt(ShmemLayout.SLOT_SEARCH_COLUMNS_LEN);
                String sfSnap  = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                String sfNs    = readStr(req, ShmemLayout.SLOT_NAMESPACE);
                String sfTable = readStr(req, ShmemLayout.SLOT_TABLE);
                byte[] sfArena = new byte[dataSize2];
                if (dataSize2 > 0) { req.position(SocketProtocol.HEADER_SIZE); req.get(sfArena); }
                try {
                    java.util.List<String> sfCols = new java.util.ArrayList<>();
                    int sfPos = 0;
                    while (sfPos < colsLen2) {
                        int sfStart = sfPos;
                        while (sfPos < colsLen2 && sfArena[sfPos] != 0) sfPos++;
                        if (sfPos > sfStart) sfCols.add(new String(sfArena, sfStart, sfPos - sfStart, java.nio.charset.StandardCharsets.UTF_8));
                        sfPos++;
                    }
                    byte[] sfV1 = java.util.Arrays.copyOfRange(sfArena, colsLen2, colsLen2 + v1Size2);
                    byte[] sfV2 = v2Size2 > 0 ? java.util.Arrays.copyOfRange(sfArena, colsLen2 + v1Size2, colsLen2 + v1Size2 + v2Size2) : null;
                    ssg.mdb.api.FragmentSearchOp sfOp = ssg.mdb.api.FragmentSearchOp.values()[Math.min(opOrd2, ssg.mdb.api.FragmentSearchOp.values().length - 1)];
                    ssg.mdb.api.FragmentSearchRequest sfReq = new ssg.mdb.api.FragmentSearchRequest(sfSnap, sfNs, sfTable, sfCols, sfOp, sfV1, sfV2);
                    java.util.List<Long> sfIds = fileStore.searchFragments(sfReq);
                    byte[] resultBytes = new byte[sfIds.size() * 8];
                    java.nio.ByteBuffer rb = java.nio.ByteBuffer.wrap(resultBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    for (long sfId : sfIds) rb.putLong(sfId);
                    byte[] resp = new byte[SocketProtocol.HEADER_SIZE + resultBytes.length];
                    ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                    b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                    b.putLong(ShmemLayout.SLOT_DATA_SIZE, resultBytes.length);
                    System.arraycopy(resultBytes, 0, resp, SocketProtocol.HEADER_SIZE, resultBytes.length);
                    yield resp;
                } catch (MdbException e) { yield errorResponse(1); }
            }
            case ShmemLayout.CMD_SEARCH_ROWS -> {
                if (fileStore == null) yield errorResponse(99);
                int srDataSize = (int) req.getLong(ShmemLayout.SLOT_DATA_SIZE);
                int srOpOrd    = req.getInt(ShmemLayout.SLOT_SEARCH_OP);
                int srV1Size   = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE1_SIZE);
                int srV2Size   = req.getInt(ShmemLayout.SLOT_SEARCH_VALUE2_SIZE);
                int srColsLen  = req.getInt(ShmemLayout.SLOT_SEARCH_COLUMNS_LEN);
                String srSnap  = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                String srNs    = readStr(req, ShmemLayout.SLOT_NAMESPACE);
                String srTable = readStr(req, ShmemLayout.SLOT_TABLE);
                byte[] srArena = new byte[srDataSize];
                if (srDataSize > 0) { req.position(SocketProtocol.HEADER_SIZE); req.get(srArena); }
                try {
                    java.util.List<String> srCols = new java.util.ArrayList<>();
                    int srPos = 0;
                    while (srPos < srColsLen && srPos < srArena.length) {
                        int srStart = srPos;
                        while (srPos < srColsLen && srPos < srArena.length && srArena[srPos] != 0) srPos++;
                        if (srPos > srStart) srCols.add(new String(srArena, srStart, srPos - srStart, java.nio.charset.StandardCharsets.UTF_8));
                        srPos++;
                    }
                    byte[] srV1 = srV1Size > 0 ? java.util.Arrays.copyOfRange(srArena, srColsLen, srColsLen + srV1Size) : new byte[0];
                    byte[] srV2 = srV2Size > 0 ? java.util.Arrays.copyOfRange(srArena, srColsLen + srV1Size, srColsLen + srV1Size + srV2Size) : null;
                    java.util.List<String> srResultCols = new java.util.ArrayList<>();
                    int srRcPos = srColsLen + srV1Size + srV2Size;
                    while (srRcPos < srArena.length) {
                        int srStart = srRcPos;
                        while (srRcPos < srArena.length && srArena[srRcPos] != 0) srRcPos++;
                        if (srRcPos > srStart) srResultCols.add(new String(srArena, srStart, srRcPos - srStart, java.nio.charset.StandardCharsets.UTF_8));
                        srRcPos++;
                    }
                    ssg.mdb.api.FragmentSearchOp srOp = ssg.mdb.api.FragmentSearchOp.values()[Math.min(srOpOrd, ssg.mdb.api.FragmentSearchOp.values().length - 1)];
                    ssg.mdb.api.FragmentSearchRequest srReq = new ssg.mdb.api.FragmentSearchRequest(srSnap, srNs, srTable, srCols, srOp, srV1, srV2, srResultCols.isEmpty() ? null : srResultCols, false);
                    SearchResult srResult = fileStore.searchRows(srReq);
                    String srJson = searchResultToJson(srResult);
                    byte[] srJsonBytes = srJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    // Truncate if exceeds UDP cap
                    if (srJsonBytes.length > UDP_SEARCH_CAP) {
                        srJsonBytes = "{\"complete\":false,\"rows\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    }
                    byte[] resp = new byte[SocketProtocol.HEADER_SIZE + srJsonBytes.length];
                    ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                    b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                    b.putLong(ShmemLayout.SLOT_DATA_SIZE, srJsonBytes.length);
                    System.arraycopy(srJsonBytes, 0, resp, SocketProtocol.HEADER_SIZE, srJsonBytes.length);
                    yield resp;
                } catch (MdbException e) { yield errorResponse(1); }
            }
            case ShmemLayout.CMD_SEARCH_POLL -> {
                if (fileStore == null) yield errorResponse(99);
                String spToken = readStr(req, ShmemLayout.SLOT_SEARCH_TOKEN);
                SearchResult spResult = pendingSearches.get(spToken);
                if (spResult == null) yield errorResponse(4);
                boolean spComplete = spResult.complete();
                if (spComplete) pendingSearches.remove(spToken);
                String spJson = searchResultToJson(spResult);
                byte[] spJsonBytes = spJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (spJsonBytes.length > UDP_SEARCH_CAP) {
                    spJsonBytes = "{\"complete\":false,\"rows\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                byte[] spResp = new byte[SocketProtocol.HEADER_SIZE + spJsonBytes.length];
                ByteBuffer spBuf = ByteBuffer.wrap(spResp).order(ByteOrder.LITTLE_ENDIAN);
                spBuf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                spBuf.putLong(ShmemLayout.SLOT_DATA_SIZE, spJsonBytes.length);
                spBuf.put(ShmemLayout.SLOT_RESULT_BOOL, (byte)(spComplete ? 1 : 0));
                System.arraycopy(spJsonBytes, 0, spResp, SocketProtocol.HEADER_SIZE, spJsonBytes.length);
                yield spResp;
            }
            case ShmemLayout.CMD_MATERIALIZE_SNAPSHOT -> {
                if (fileStore == null) yield errorResponse(99);
                String msSource = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                String msTarget = readStr(req, ShmemLayout.SLOT_TX_TARGET);
                try {
                    fileStore.materializeSnapshot(msSource, msTarget);
                    yield doneResponse();
                } catch (MdbException e) { yield errorResponse(2); }
            }
            case ShmemLayout.CMD_VALIDATE_TX -> {
                if (txHandler == null) yield errorResponse(99);
                String txSnap = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                String target = readStr(req, ShmemLayout.SLOT_TX_TARGET);
                ValidationReport report = txHandler.validateTx(txSnap, target);
                byte[] json = validationReportToJson(report);
                byte[] resp = new byte[SocketProtocol.HEADER_SIZE + json.length];
                ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(ShmemLayout.SLOT_STATUS, report.passed() ? ShmemLayout.STATUS_DONE : ShmemLayout.STATUS_ERROR);
                if (!report.passed()) b.putInt(ShmemLayout.SLOT_ERROR_CODE, 10);
                b.putLong(ShmemLayout.SLOT_DATA_SIZE, json.length);
                System.arraycopy(json, 0, resp, SocketProtocol.HEADER_SIZE, json.length);
                yield resp;
            }
            case ShmemLayout.CMD_COMMIT_DELTA_TX -> {
                if (txHandler == null) yield errorResponse(99);
                String txSnap = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                String target = readStr(req, ShmemLayout.SLOT_TX_TARGET);
                String deltaName = txHandler.commitDeltaTx(txSnap, target);
                if (deltaName == null) { yield errorResponse(2); }
                byte[] nameBytes = deltaName.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] resp = new byte[SocketProtocol.HEADER_SIZE + nameBytes.length];
                ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                b.putLong(ShmemLayout.SLOT_DATA_SIZE, nameBytes.length);
                System.arraycopy(nameBytes, 0, resp, SocketProtocol.HEADER_SIZE, nameBytes.length);
                yield resp;
            }
            case ShmemLayout.CMD_VACUUM -> {
                if (store instanceof FileFragmentStore fs) {
                    try {
                        String snapshot = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                        String namespace = readStr(req, ShmemLayout.SLOT_NAMESPACE);
                        String table = readStr(req, ShmemLayout.SLOT_TABLE);
                        VacuumResult result = fs.vacuum(VacuumRequest.table(snapshot, namespace, table));
                        String json = "{\"tablesProcessed\":" + result.tablesProcessed() + "}";
                        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
                        byte[] resp = new byte[SocketProtocol.HEADER_SIZE + jsonBytes.length];
                        ByteBuffer b = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
                        b.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
                        b.putLong(ShmemLayout.SLOT_DATA_SIZE, jsonBytes.length);
                        System.arraycopy(jsonBytes, 0, resp, SocketProtocol.HEADER_SIZE, jsonBytes.length);
                        yield resp;
                    } catch (MdbException e) { yield errorResponse(2); }
                } else { yield errorResponse(99); }
            }
            case ShmemLayout.CMD_DROP_TABLE_DATA, ShmemLayout.CMD_DROP_TABLE -> {
                if (store instanceof FileFragmentStore fs) {
                    try {
                        String snapshot = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
                        String namespace = readStr(req, ShmemLayout.SLOT_NAMESPACE);
                        String table = readStr(req, ShmemLayout.SLOT_TABLE);
                        fs.drop(new DropRequest(snapshot, namespace, table, cmd == ShmemLayout.CMD_DROP_TABLE));
                        yield doneResponse();
                    } catch (ReferentialIntegrityException e) { yield errorResponse(20); }
                    catch (MdbException e) { yield errorResponse(2); }
                } else { yield errorResponse(99); }
            }
            case ShmemLayout.CMD_SHUTDOWN -> { running = false; yield doneResponse(); }
            default -> errorResponse(99);
        };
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

    private byte[] loadResponse(Fragment f, int algCode) {
        if (f == null) {
            byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
            ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
            return resp;
        }
        byte[] data = f.data();
        int origSize = data.length;
        try {
            if (compressionMode != CompressionMode.CLIENT_SIDE) {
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
        } catch (MdbException e) {
            return errorResponse(1);
        }
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE + data.length];
        ByteBuffer buf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, data.length);
        buf.putLong(ShmemLayout.SLOT_ORIGINAL_SIZE, origSize);
        System.arraycopy(data, 0, resp, SocketProtocol.HEADER_SIZE, data.length);
        return resp;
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

    private byte[] doneResponse() {
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
        ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_DONE);
        return resp;
    }

    private byte[] errorResponse(int code) {
        byte[] resp = new byte[SocketProtocol.HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_STATUS, ShmemLayout.STATUS_ERROR);
        buf.putInt(ShmemLayout.SLOT_ERROR_CODE, code);
        return resp;
    }

    private static FragmentId readId(ByteBuffer req) {
        String snap  = readStr(req, ShmemLayout.SLOT_SNAPSHOT);
        String ns    = readStr(req, ShmemLayout.SLOT_NAMESPACE);
        String tbl   = readStr(req, ShmemLayout.SLOT_TABLE);
        String col   = readStr(req, ShmemLayout.SLOT_COLUMN);
        long fragId  = req.getLong(ShmemLayout.SLOT_FRAGMENT_ID);
        return new FragmentId(snap, ns, tbl, col, fragId);
    }

    private static String readStr(ByteBuffer buf, int offset) {
        byte[] bytes = new byte[ShmemLayout.STRING_FIELD_LEN];
        for (int i = 0; i < bytes.length; i++) {
            byte b = buf.get(offset + i);
            if (b == 0) return new String(bytes, 0, i, StandardCharsets.UTF_8);
            bytes[i] = b;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        running = false;
        if (socket != null) socket.close();
    }
}
