package ssg.mdb.distributed.core;

import ssg.mdb.api.*;
import ssg.mdb.api.PartialFragmentDecider;
import ssg.mdb.api.PartialFragmentPayload;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentMeta;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Binary protocol for transferring a delta snapshot over a TCP stream.
 *
 * <p>Frame format:
 * <pre>
 *   [4 bytes BE: fragment count]
 *   For each fragment:
 *     [4 bytes BE: JSON metadata length]
 *     [JSON: {"snapshot":"...","ns":"...","table":"...","col":"...","id":123}]
 *     [4 bytes BE: fragment data length]
 *     [fragment bytes]
 * </pre>
 */
public final class DeltaPushProtocol {

    private DeltaPushProtocol() {}

    /**
     * Write all {@code .frag} and {@code .sfrag} files found in {@code txSnapshotDir} to
     * {@code out} using the binary delta frame format.
     *
     * @param txSnapshotDir directory containing the tx snapshot fragments
     * @param snapshot      logical snapshot name embedded in the metadata JSON
     * @param ns            namespace (may be empty; real value is taken from directory structure)
     * @param out           destination stream (not closed by this method)
     */
    public static void writeDelta(Path txSnapshotDir, String snapshot, String ns, OutputStream out)
            throws IOException {
        writeDelta(txSnapshotDir, snapshot, ns, out, false);
    }

    /**
     * Write all {@code .frag} and {@code .sfrag} files found in {@code txSnapshotDir} to
     * {@code out} using the binary delta frame format, optionally encoding sparse structured
     * fragments as partial fragments when {@code modifiedRows / totalRows < 0.25}.
     *
     * @param txSnapshotDir          directory containing the tx snapshot fragments
     * @param snapshot               logical snapshot name embedded in the metadata JSON
     * @param ns                     namespace (may be empty; real value is taken from directory structure)
     * @param out                    destination stream (not closed by this method)
     * @param usePartialOptimization if true, sparse structured fragments are encoded as partials
     */
    public static void writeDelta(Path txSnapshotDir, String snapshot, String ns, OutputStream out,
                                   boolean usePartialOptimization) throws IOException {
        List<FragmentEntry> entries = collectFragments(txSnapshotDir, snapshot, usePartialOptimization);
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeInt(entries.size());
        for (FragmentEntry e : entries) {
            byte[] meta = e.metaJson.getBytes(StandardCharsets.UTF_8);
            dos.writeInt(meta.length);
            dos.write(meta);
            dos.writeInt(e.data.length);
            dos.write(e.data);
        }
        dos.flush();
    }

    /**
     * Read fragments from {@code in} and write them into {@code baseDir/{txName}/}.
     *
     * @param in      source stream (not closed by this method)
     * @param baseDir parent directory under which a new temp snapshot directory will be created
     * @param txName  name of the subdirectory to create (e.g. the tx snapshot name)
     * @return path to the directory that was written
     */
    public static Path readDelta(InputStream in, Path baseDir, String txName) throws IOException {
        Path txDir = baseDir.resolve(txName);
        DataInputStream dis = new DataInputStream(in);
        int count = dis.readInt();
        for (int i = 0; i < count; i++) {
            int metaLen = dis.readInt();
            byte[] metaBytes = dis.readNBytes(metaLen);
            String meta = new String(metaBytes, StandardCharsets.UTF_8);

            int dataLen = dis.readInt();
            byte[] data = dis.readNBytes(dataLen);

            // Parse meta
            String fragSnapshot = jsonString(meta, "snapshot");
            String fragNs       = jsonString(meta, "ns");
            String fragTable    = jsonString(meta, "table");
            String fragCol      = jsonString(meta, "col");
            long fragId         = jsonLong(meta, "id");
            boolean sfrag       = jsonBoolean(meta, "sfrag");
            boolean partial     = jsonBoolean(meta, "partial");

            // Skip _temp namespace fragments — they are node-local and must never reach master
            if (TemporaryNamespace.isTemporary(fragNs)) continue;

            // partial fragments: store as .pfrag so FileFragmentStore.save() can merge them
            String ext = partial ? ".pfrag" : (sfrag ? ".sfrag" : ".frag");
            Path dest = txDir.resolve(fragNs).resolve(fragTable).resolve(fragCol)
                    .resolve(fragId + ext);
            Files.createDirectories(dest.getParent());
            Files.write(dest, data);
        }
        return txDir;
    }

    /**
     * List all {@link FragmentId}s found by scanning {@code txSnapshotDir} for fragment files.
     *
     * @param txSnapshotDir the snapshot directory to scan
     * @param snapshot      the logical snapshot name to embed in each FragmentId
     * @param ns            unused (namespace comes from directory structure)
     */
    public static List<FragmentId> listChangedFragments(Path txSnapshotDir, String snapshot, String ns)
            throws IOException {
        List<FragmentEntry> entries = collectFragments(txSnapshotDir, snapshot);
        return entries.stream().map(e -> e.fragmentId).toList();
    }

    // ── internals ────────────────────────────────────────────────────────────

    private record FragmentEntry(FragmentId fragmentId, String metaJson, byte[] data) {}

    private static List<FragmentEntry> collectFragments(Path dir, String snapshot) throws IOException {
        return collectFragments(dir, snapshot, false);
    }

    private static List<FragmentEntry> collectFragments(Path dir, String snapshot,
                                                         boolean usePartialOptimization)
            throws IOException {
        List<FragmentEntry> entries = new ArrayList<>();
        if (!Files.exists(dir)) return entries;

        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(p -> {
                String name = p.getFileName().toString();
                return name.endsWith(".frag") || name.endsWith(".sfrag");
            }).forEach(p -> {
                try {
                    // Directory structure: <dir>/<ns>/<table>/<col>/<id>.frag
                    Path rel = dir.relativize(p);
                    if (rel.getNameCount() < 4) return;
                    String fragNs    = rel.getName(0).toString();
                    String fragTable = rel.getName(1).toString();
                    String fragCol   = rel.getName(2).toString();
                    String filename  = rel.getName(3).toString();
                    boolean sfrag    = filename.endsWith(".sfrag");
                    String idStr     = filename.replaceAll("\\.(s?frag)$", "");
                    long fragId      = Long.parseLong(idStr);

                    byte[] data = Files.readAllBytes(p);

                    boolean usePartial = false;
                    if (usePartialOptimization && sfrag && StructuredPayload.isStructured(data)) {
                        Object[] decoded = StructuredPayload.decode(data);
                        StructuredFragmentMeta meta = (StructuredFragmentMeta) decoded[0];
                        byte[] fragData = (byte[]) decoded[1];
                        if (meta.countAll() > 0
                                && PartialFragmentDecider.preferPartial(
                                    (int) meta.countModified(), (int) meta.countAll())) {
                            // Build partial: only modified rows
                            data = encodeAsPartial(meta, fragData);
                            usePartial = true;
                        }
                    }

                    FragmentId fid = new FragmentId(snapshot, fragNs, fragTable, fragCol, fragId);
                    String metaJson = buildMeta(snapshot, fragNs, fragTable, fragCol, fragId, sfrag, usePartial);
                    entries.add(new FragmentEntry(fid, metaJson, data));
                } catch (Exception ignored) {}
            });
        }
        return entries;
    }

    /**
     * Encode only the modified rows of a structured fragment as a partial fragment payload.
     */
    private static byte[] encodeAsPartial(StructuredFragmentMeta meta, byte[] fragData) {
        int totalRows = (int) meta.countAll();
        if (totalRows == 0) return new byte[0];

        // Infer entry size from data length
        if (fragData.length == 0 || fragData.length % totalRows != 0) {
            return new byte[0]; // variable-length — cannot encode as partial
        }
        int entrySize = fragData.length / totalRows;

        // Collect modified row indices and their data
        java.util.List<Integer> modifiedRows = new java.util.ArrayList<>();
        for (int r = 0; r < totalRows; r++) {
            int nibble = meta.rowFlag(r);
            if (StructuredFragmentMeta.isModified(nibble)) {
                modifiedRows.add(r);
            }
        }

        int partialCount = modifiedRows.size();
        int[] rowIndex = new int[partialCount];
        byte[] partialData = new byte[partialCount * entrySize];
        int flagBytes = (partialCount + 1) / 2;
        byte[] rowFlags = new byte[flagBytes];

        for (int i = 0; i < partialCount; i++) {
            int fullRow = modifiedRows.get(i);
            rowIndex[i] = fullRow;
            System.arraycopy(fragData, fullRow * entrySize, partialData, i * entrySize, entrySize);
            int nibble = meta.rowFlag(fullRow);
            StructuredFragmentMeta.setRowFlag(rowFlags, i, nibble);
        }

        PartialFragmentMeta pmeta = new PartialFragmentMeta(
            totalRows, partialCount, meta.state(), meta.lastChangeMs(), rowIndex, rowFlags);
        return PartialFragmentPayload.encode(pmeta, partialData);
    }

    private static String buildMeta(String snapshot, String ns, String table, String col,
                                     long id, boolean sfrag) {
        return buildMeta(snapshot, ns, table, col, id, sfrag, false);
    }

    private static String buildMeta(String snapshot, String ns, String table, String col,
                                     long id, boolean sfrag, boolean partial) {
        return "{\"snapshot\":\"" + snapshot + "\",\"ns\":\"" + ns + "\",\"table\":\"" + table
                + "\",\"col\":\"" + col + "\",\"id\":" + id + ",\"sfrag\":" + sfrag
                + ",\"partial\":" + partial + "}";
    }

    private static String jsonString(String json, String key) {
        return DistributedProtocol.jsonString(json, key);
    }

    private static long jsonLong(String json, String key) {
        return DistributedProtocol.jsonLong(json, key);
    }

    private static boolean jsonBoolean(String json, String key) {
        return DistributedProtocol.jsonBoolean(json, key);
    }
}
