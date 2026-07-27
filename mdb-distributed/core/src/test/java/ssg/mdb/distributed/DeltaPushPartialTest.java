package ssg.mdb.distributed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.api.StructuredFragmentMeta.FragmentState;
import ssg.mdb.distributed.core.DeltaPushProtocol;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

import static org.junit.jupiter.api.Assertions.*;

class DeltaPushPartialTest {

    private static final int ENTRY_SIZE = 5; // 1 flag + 4 value bytes

    /** Build a .sfrag with the given total rows and modified count. */
    private byte[] buildSfrag(int totalRows, int modifiedRows) {
        byte[] data = new byte[totalRows * ENTRY_SIZE];
        byte[] rowFlags = new byte[(totalRows + 1) / 2];
        for (int i = 0; i < totalRows; i++) {
            boolean mod = i < modifiedRows;
            data[i * ENTRY_SIZE] = (byte) (3 | (mod ? 0x80 : 0)); // HAS_VALUE [| MODIFIED]
            data[i * ENTRY_SIZE + 1] = (byte) (i + 1);
            int nibble = StructuredFragmentMeta.makeNibble(3, mod);
            StructuredFragmentMeta.setRowFlag(rowFlags, i, nibble);
        }
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{1}, new byte[]{(byte) totalRows},
            totalRows, totalRows, modifiedRows, 0L, 0L,
            FragmentState.NEW, 0L, rowFlags, 0L);
        return StructuredPayload.encode(meta, data);
    }

    private Path writeSnapshotDir(Path baseDir, byte[] sfragData) throws IOException {
        Path txDir = baseDir.resolve("tx1");
        Path colDir = txDir.resolve("ns").resolve("tbl").resolve("col");
        Files.createDirectories(colDir);
        Files.write(colDir.resolve("1.sfrag"), sfragData);
        return txDir;
    }

    /** Parse a field value from raw JSON like {"partial":true,...} */
    private boolean extractPartialFlag(String json) {
        // find "partial": then true/false
        int idx = json.indexOf("\"partial\":");
        if (idx < 0) return false;
        String rest = json.substring(idx + 10).trim();
        return rest.startsWith("true");
    }

    @Test
    void testDeltaPushUsesPartialWhenSparse(@TempDir Path baseDir) throws Exception {
        // 100 rows, 10 modified = 10% < 25% → should use partial
        byte[] sfrag = buildSfrag(100, 10);
        Path txDir = writeSnapshotDir(baseDir, sfrag);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DeltaPushProtocol.writeDelta(txDir, "snap1", "ns", bos, true);
        byte[] wire = bos.toByteArray();

        // Parse wire: [4 count][4 metaLen][meta bytes][4 dataLen][data]
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(wire));
        int count = dis.readInt();
        assertEquals(1, count);
        int metaLen = dis.readInt();
        byte[] metaBytes = dis.readNBytes(metaLen);
        String metaJson = new String(metaBytes, StandardCharsets.UTF_8);

        assertTrue(extractPartialFlag(metaJson),
            "Expected partial=true in meta JSON: " + metaJson);

        // Data should start with PFRAG_MAGIC
        int dataLen = dis.readInt();
        byte[] data = dis.readNBytes(dataLen);
        assertTrue(PartialFragmentPayload.isPartial(data),
            "Wire payload should be a partial fragment");
    }

    @Test
    void testDeltaPushUsesFullWhenDense(@TempDir Path baseDir) throws Exception {
        // 100 rows, 50 modified = 50% >= 25% → should use full
        byte[] sfrag = buildSfrag(100, 50);
        Path txDir = writeSnapshotDir(baseDir, sfrag);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DeltaPushProtocol.writeDelta(txDir, "snap1", "ns", bos, true);
        byte[] wire = bos.toByteArray();

        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(wire));
        int count = dis.readInt();
        assertEquals(1, count);
        int metaLen = dis.readInt();
        byte[] metaBytes = dis.readNBytes(metaLen);
        String metaJson = new String(metaBytes, StandardCharsets.UTF_8);

        assertFalse(extractPartialFlag(metaJson),
            "Expected partial=false in meta JSON: " + metaJson);

        // Data should start with STRUCT_MAGIC
        int dataLen = dis.readInt();
        byte[] data = dis.readNBytes(dataLen);
        assertTrue(StructuredPayload.isStructured(data),
            "Wire payload should be a full structured fragment");
    }
}
