package ssg.mdb.server;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Metadata for a delta snapshot stored in {@code _delta_meta.json}.
 *
 * <p>A delta snapshot contains only the fragments that changed relative to a
 * base snapshot. Fragment resolution walks the delta chain: if a fragment is
 * not found in the delta and is not in the deletions set, look in the base.
 *
 * <p>Delta snapshot directory name: {@code _delta_<uuid8>_of_<baseSnapshot>}.
 *
 * <p>JSON format:
 * <pre>
 * {
 *   "type": "delta",
 *   "baseSnapshot": "live",
 *   "createdMs": 1718000000000,
 *   "deletions": ["ns/table/col/1.sfrag", "ns/table/col/2.sfrag"]
 * }
 * </pre>
 */
public record DeltaSnapshotDescriptor(
    String      baseSnapshot,
    long        createdMs,
    Set<String> deletions   // relative paths (from snapshot root) that are deleted in this delta
) {
    public DeltaSnapshotDescriptor {
        deletions = Collections.unmodifiableSet(new LinkedHashSet<>(deletions));
    }

    /** Returns true if the given relative path has been deleted in this delta. */
    public boolean isDeleted(String relativePath) {
        return deletions.contains(relativePath);
    }

    /** Save to {@code _delta_meta.json}. */
    public void save(Path metaFile) throws IOException {
        Files.createDirectories(metaFile.getParent());
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"type\": \"delta\",\n");
        sb.append("  \"baseSnapshot\": \"").append(escape(baseSnapshot)).append("\",\n");
        sb.append("  \"createdMs\": ").append(createdMs).append(",\n");
        sb.append("  \"deletions\": [");
        boolean first = true;
        for (String d : deletions) {
            if (!first) sb.append(", ");
            first = false;
            sb.append('"').append(escape(d)).append('"');
        }
        sb.append("]\n}\n");
        byte[] json = sb.toString().getBytes(StandardCharsets.UTF_8);
        Path tmp = metaFile.resolveSibling(metaFile.getFileName() + ".tmp");
        Files.write(tmp, json);
        Files.move(tmp, metaFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Load from a {@code _delta_meta.json} file. */
    public static DeltaSnapshotDescriptor load(Path metaFile) throws IOException {
        String json = Files.readString(metaFile, StandardCharsets.UTF_8);
        String base = extractStringField(json, "baseSnapshot");
        long createdMs = extractLongField(json, "createdMs");
        Set<String> deletions = new LinkedHashSet<>(extractStringArray(json, "deletions"));
        return new DeltaSnapshotDescriptor(base, createdMs, deletions);
    }

    /** Returns true if the snapshot directory contains a {@code _delta_meta.json} file. */
    public static boolean isDelta(Path snapshotDir) {
        return Files.exists(snapshotDir.resolve("_delta_meta.json"));
    }

    /** Create a new descriptor with an added deletion. */
    public DeltaSnapshotDescriptor withDeletion(String relativePath) {
        Set<String> newDeletions = new LinkedHashSet<>(deletions);
        newDeletions.add(relativePath);
        return new DeltaSnapshotDescriptor(baseSnapshot, createdMs, newDeletions);
    }

    /** Create a new descriptor with a deletion removed (because the fragment was re-added). */
    public DeltaSnapshotDescriptor withoutDeletion(String relativePath) {
        Set<String> newDeletions = new LinkedHashSet<>(deletions);
        newDeletions.remove(relativePath);
        return new DeltaSnapshotDescriptor(baseSnapshot, createdMs, newDeletions);
    }

    // ── trivial JSON helpers ──────────────────────────────────────────────────

    private static String extractStringField(String json, String field) {
        String pattern = "\"" + field + "\"";
        int i = json.indexOf(pattern);
        if (i < 0) return "";
        int colon = json.indexOf(':', i + pattern.length());
        if (colon < 0) return "";
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return "";
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return "";
        return json.substring(q1 + 1, q2);
    }

    private static long extractLongField(String json, String field) {
        String pattern = "\"" + field + "\"";
        int i = json.indexOf(pattern);
        if (i < 0) return 0;
        int colon = json.indexOf(':', i + pattern.length());
        if (colon < 0) return 0;
        int start = colon + 1;
        while (start < json.length() && (json.charAt(start) == ' ' || json.charAt(start) == '\n')) start++;
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) end++;
        try { return Long.parseLong(json.substring(start, end)); } catch (NumberFormatException e) { return 0; }
    }

    private static List<String> extractStringArray(String json, String field) {
        String pattern = "\"" + field + "\"";
        int i = json.indexOf(pattern);
        if (i < 0) return List.of();
        int arrayStart = json.indexOf('[', i + pattern.length());
        if (arrayStart < 0) return List.of();
        int arrayEnd = json.indexOf(']', arrayStart);
        if (arrayEnd < 0) return List.of();
        String content = json.substring(arrayStart + 1, arrayEnd);
        List<String> result = new ArrayList<>();
        int pos = 0;
        while (pos < content.length()) {
            int q1 = content.indexOf('"', pos);
            if (q1 < 0) break;
            int q2 = content.indexOf('"', q1 + 1);
            if (q2 < 0) break;
            result.add(content.substring(q1 + 1, q2));
            pos = q2 + 1;
        }
        return result;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
