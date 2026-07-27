package ssg.mdb.distributed.core;

import java.io.*;
import java.nio.charset.StandardCharsets;

/**
 * Wire-frame helpers for the distributed command protocol.
 *
 * <p>Frame format:
 * <pre>
 *   [4 bytes BE: command id]
 *   [4 bytes BE: payload length]
 *   [payload: UTF-8 JSON]
 * </pre>
 *
 * <p>This is entirely separate from the shmem slot format used by the base server.
 */
public final class DistributedProtocol {

    private DistributedProtocol() {}

    /**
     * Write a complete frame (command + JSON payload) to {@code out}.
     * Flushes the stream after writing.
     */
    public static void writeFrame(OutputStream out, int cmd, String json) throws IOException {
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeInt(cmd);
        dos.writeInt(payload.length);
        dos.write(payload);
        dos.flush();
    }

    /**
     * Read the command ID (first 4 bytes) of the next frame.
     * The caller must then call {@link #readPayload} to consume the rest of the frame.
     */
    public static int readCmd(InputStream in) throws IOException {
        return new DataInputStream(in).readInt();
    }

    /**
     * Read the payload portion of a frame (4-byte length then UTF-8 body).
     * Must be called directly after {@link #readCmd}.
     */
    public static String readPayload(InputStream in) throws IOException {
        DataInputStream dis = new DataInputStream(in);
        int len = dis.readInt();
        byte[] buf = new byte[len];
        dis.readFully(buf);
        return new String(buf, StandardCharsets.UTF_8);
    }

    /**
     * Read a complete frame (command + payload) in one call.
     * Returns a two-element array: [0]=cmd (as int boxed to Integer), [1]=json String.
     */
    public static Object[] readFrame(InputStream in) throws IOException {
        DataInputStream dis = new DataInputStream(in);
        int cmd = dis.readInt();
        int len = dis.readInt();
        byte[] buf = new byte[len];
        dis.readFully(buf);
        return new Object[]{cmd, new String(buf, StandardCharsets.UTF_8)};
    }

    // ── JSON helpers (minimal; avoids pulling in Jackson at this layer) ──────

    /** Extract a string field value from a flat JSON object. Returns null if not found. */
    public static String jsonString(String json, String key) {
        String search = "\"" + key + "\":\"";
        int idx = json.indexOf(search);
        if (idx < 0) return null;
        int start = idx + search.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    /** Extract a long field value from a flat JSON object. Returns -1 if not found. */
    public static long jsonLong(String json, String key) {
        String search = "\"" + key + "\":";
        int idx = json.indexOf(search);
        if (idx < 0) return -1L;
        int start = idx + search.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) end++;
        try { return Long.parseLong(json.substring(start, end)); }
        catch (NumberFormatException e) { return -1L; }
    }

    /** Extract a boolean field value from a flat JSON object. Returns false if not found. */
    public static boolean jsonBoolean(String json, String key) {
        String search = "\"" + key + "\":";
        int idx = json.indexOf(search);
        if (idx < 0) return false;
        return json.startsWith("true", idx + search.length());
    }

    /** Build a simple JSON object from alternating key/value pairs (strings only). */
    public static String buildJson(Object... keyValues) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < keyValues.length - 1; i += 2) {
            if (i > 0) sb.append(',');
            sb.append('"').append(keyValues[i]).append("\":");
            Object v = keyValues[i + 1];
            if (v instanceof String s) {
                sb.append('"').append(s.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            } else if (v instanceof Boolean b) {
                sb.append(b);
            } else {
                sb.append(v);
            }
        }
        sb.append('}');
        return sb.toString();
    }
}
