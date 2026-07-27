package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.shmem.ShmemLayout;
import ssg.mdb.tx.ConflictException;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Serializes MDB commands to/from the 512-byte wire format shared with the
 * shmem slot layout. Used by both TCP and UDP socket clients.
 *
 * Wire format is identical to ShmemLayout slot fields (same byte offsets).
 * dataSize bytes of payload follow the 512-byte header.
 */
public final class SocketProtocol {

    public static final int HEADER_SIZE = ShmemLayout.SLOT_SIZE; // 512

    private SocketProtocol() {}

    /** Write a SAVE request header + payload to a stream. */
    public static void writeSaveRequest(OutputStream out, FragmentId id,
            byte[] data, int algorithmCode) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_SAVE);
        buf.putInt(ShmemLayout.SLOT_ALGORITHM, algorithmCode);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, data.length);
        buf.putLong(ShmemLayout.SLOT_ORIGINAL_SIZE, data.length);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, id.snapshot());
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, id.namespace());
        writeString(buf, ShmemLayout.SLOT_TABLE, id.table());
        writeString(buf, ShmemLayout.SLOT_COLUMN, id.column());
        buf.putLong(ShmemLayout.SLOT_FRAGMENT_ID, id.fragmentId());
        out.write(header);
        out.write(data);
    }

    /** Write a LOAD request header to a stream. */
    public static void writeLoadRequest(OutputStream out, FragmentId id,
            int algorithmCode) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_LOAD);
        buf.putInt(ShmemLayout.SLOT_ALGORITHM, algorithmCode);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, 0);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, id.snapshot());
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, id.namespace());
        writeString(buf, ShmemLayout.SLOT_TABLE, id.table());
        writeString(buf, ShmemLayout.SLOT_COLUMN, id.column());
        buf.putLong(ShmemLayout.SLOT_FRAGMENT_ID, id.fragmentId());
        out.write(header);
    }

    /** Write a DELETE request header to a stream. */
    public static void writeDeleteRequest(OutputStream out, FragmentId id) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_DELETE);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, id.snapshot());
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, id.namespace());
        writeString(buf, ShmemLayout.SLOT_TABLE, id.table());
        writeString(buf, ShmemLayout.SLOT_COLUMN, id.column());
        buf.putLong(ShmemLayout.SLOT_FRAGMENT_ID, id.fragmentId());
        out.write(header);
    }

    /** Write an EXISTS request header to a stream. */
    public static void writeExistsRequest(OutputStream out, FragmentId id) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_EXISTS);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, id.snapshot());
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, id.namespace());
        writeString(buf, ShmemLayout.SLOT_TABLE, id.table());
        writeString(buf, ShmemLayout.SLOT_COLUMN, id.column());
        buf.putLong(ShmemLayout.SLOT_FRAGMENT_ID, id.fragmentId());
        out.write(header);
    }

    /** Write a COMMIT_TX request header to a stream. */
    public static void writeCommitTxRequest(OutputStream out, String txSnapshot,
            String targetSnapshot) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_COMMIT_TX);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, txSnapshot);
        writeString(buf, ShmemLayout.SLOT_TX_TARGET, targetSnapshot);
        out.write(header);
    }

    /** Write a ROLLBACK_TX request header to a stream. */
    public static void writeRollbackTxRequest(OutputStream out, String txSnapshot) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_ROLLBACK_TX);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, txSnapshot);
        out.write(header);
    }

    /** Check response status for a COMMIT_TX; throws ConflictException on error code 1. */
    public static void checkStatusForCommitTx(ByteBuffer resp, String txSnapshot) throws MdbException {
        int status = resp.getInt(ShmemLayout.SLOT_STATUS);
        if (status == ShmemLayout.STATUS_ERROR) {
            int errCode = resp.getInt(ShmemLayout.SLOT_ERROR_CODE);
            if (errCode == 1) throw new ConflictException(txSnapshot, "server-side conflict");
            throw new MdbStorageException("Server commitTx error code: " + errCode);
        }
    }

    /** Read a response header from a stream. Returns a ByteBuffer over the header bytes. */
    public static ByteBuffer readResponseHeader(InputStream in) throws IOException {
        byte[] header = in.readNBytes(HEADER_SIZE);
        if (header.length < HEADER_SIZE) throw new EOFException("Server closed connection");
        return ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Read the response payload (fragment data for LOAD responses). */
    public static byte[] readResponsePayload(InputStream in, ByteBuffer respHeader) throws IOException {
        long size = respHeader.getLong(ShmemLayout.SLOT_DATA_SIZE);
        if (size <= 0) return null;
        byte[] data = in.readNBytes((int) size);
        if (data.length < size) throw new EOFException("Truncated payload");
        return data;
    }

    /** Check response status; throw if ERROR. */
    public static void checkStatus(ByteBuffer resp) throws MdbException {
        int status = resp.getInt(ShmemLayout.SLOT_STATUS);
        if (status == ShmemLayout.STATUS_ERROR) {
            throw new MdbStorageException("Server error code: " + resp.getInt(ShmemLayout.SLOT_ERROR_CODE));
        }
    }

    /** Write a CMD_CAPABILITIES request to probe server capability bitmask. */
    public static void writeCapabilitiesRequest(OutputStream out) throws IOException {
        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_CAPABILITIES);
        out.write(header);
    }

    /**
     * Write a CMD_SEARCH_FRAGMENTS request.
     * Arena layout: [columns null-terminated][value1][value2]
     */
    public static void writeSearchFragmentsRequest(OutputStream out, FragmentSearchRequest req) throws IOException {
        byte[] colsBytes = encodeColumns(req.columns());
        byte[] v1 = req.value1() != null ? req.value1() : new byte[0];
        byte[] v2 = req.value2() != null ? req.value2() : new byte[0];
        int totalArenaSize = colsBytes.length + v1.length + v2.length;

        byte[] header = new byte[HEADER_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(ShmemLayout.SLOT_COMMAND_TYPE, ShmemLayout.CMD_SEARCH_FRAGMENTS);
        buf.putLong(ShmemLayout.SLOT_DATA_SIZE, totalArenaSize);
        buf.putInt(ShmemLayout.SLOT_SEARCH_OP, req.op().ordinal());
        buf.putInt(ShmemLayout.SLOT_SEARCH_VALUE1_SIZE, v1.length);
        buf.putInt(ShmemLayout.SLOT_SEARCH_VALUE2_SIZE, v2.length);
        buf.putInt(ShmemLayout.SLOT_SEARCH_COLUMNS_LEN, colsBytes.length);
        writeString(buf, ShmemLayout.SLOT_SNAPSHOT, req.snapshot());
        writeString(buf, ShmemLayout.SLOT_NAMESPACE, req.namespace());
        writeString(buf, ShmemLayout.SLOT_TABLE, req.table());
        out.write(header);
        out.write(colsBytes);
        out.write(v1);
        out.write(v2);
    }

    /** Decode a search response payload into a list of fragment IDs. */
    public static java.util.List<Long> decodeSearchResponse(byte[] payload) {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        if (payload == null) return ids;
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        while (buf.remaining() >= 8) ids.add(buf.getLong());
        return ids;
    }

    private static byte[] encodeColumns(java.util.List<String> columns) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        for (String col : columns) {
            bos.write(col.getBytes(StandardCharsets.UTF_8));
            bos.write(0); // null terminator
        }
        return bos.toByteArray();
    }

    private static void writeString(ByteBuffer buf, int offset, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        int len = Math.min(bytes.length, ShmemLayout.STRING_FIELD_LEN - 1);
        for (int i = 0; i < len; i++) buf.put(offset + i, bytes[i]);
        buf.put(offset + len, (byte) 0);
    }
}
