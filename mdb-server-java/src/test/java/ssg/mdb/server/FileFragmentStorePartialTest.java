package ssg.mdb.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentDecoded;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentMeta;
import ssg.mdb.api.StructuredFragmentMeta.FragmentState;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FileFragmentStorePartialTest {

    @TempDir
    Path tmpDir;

    private static final int ENTRY_SIZE = 5; // 1 flag + 4 value bytes
    private static final int TOTAL_ROWS = 10;

    private FragmentId makeId() {
        return new FragmentId("", "ns", "tbl", "col", 1L);
    }

    private byte[] makeFullData(int rows) {
        byte[] data = new byte[rows * ENTRY_SIZE];
        for (int i = 0; i < rows; i++) {
            data[i * ENTRY_SIZE] = 3; // FLAG_HAS_VALUE
            data[i * ENTRY_SIZE + 1] = (byte) (i + 1);
        }
        return data;
    }

    private StructuredFragmentMeta makeFullMeta(int rows) {
        return new StructuredFragmentMeta(
            new byte[]{1}, new byte[]{(byte) rows},
            rows, rows, 0L, 0L, 0L,
            FragmentState.NEW, 0L, null, 0L);
    }

    @Test
    void testSavePartialAppliesAsFullMerge(@TempDir Path baseDir) throws Exception {
        FileFragmentStore store = new FileFragmentStore(baseDir);
        FragmentId id = makeId();

        // First save a full .sfrag
        byte[] fullData = makeFullData(TOTAL_ROWS);
        StructuredFragmentMeta fullMeta = makeFullMeta(TOTAL_ROWS);
        byte[] fullEncoded = StructuredPayload.encode(fullMeta, fullData);
        store.save(Fragment.uncompressed(id, fullEncoded));

        // Now prepare a partial that modifies rows [2, 7]
        int[] rowIndex = {2, 7};
        byte[] partialData = new byte[2 * ENTRY_SIZE];
        partialData[0] = (byte) (3 | 0x80); // HAS_VALUE | MODIFIED
        partialData[1] = (byte) 99;          // new value at row 2
        partialData[5] = (byte) (3 | 0x80);
        partialData[6] = (byte) 77;          // new value at row 7

        PartialFragmentMeta pmeta = new PartialFragmentMeta(
            TOTAL_ROWS, 2L, FragmentState.NEW, 0L, rowIndex, null);
        byte[] pfragBytes = PartialFragmentPayload.encode(pmeta, partialData);

        // Save partial
        store.save(Fragment.uncompressed(id, pfragBytes));

        // Load result and verify merge
        Fragment loaded = store.load(id);
        assertNotNull(loaded);
        assertTrue(loaded.isStructured());
        byte[] merged = loaded.data();
        assertEquals(TOTAL_ROWS * ENTRY_SIZE, merged.length);

        // Rows 2 and 7 should have the new values
        assertEquals((byte) 99, merged[2 * ENTRY_SIZE + 1]);
        assertEquals((byte) 77, merged[7 * ENTRY_SIZE + 1]);
        // Row 0 should be unchanged
        assertEquals((byte) 1, merged[0 * ENTRY_SIZE + 1]);
        // Row 5 should be unchanged (original = 6)
        assertEquals((byte) 6, merged[5 * ENTRY_SIZE + 1]);
    }

    @Test
    void testMergePartialIntoFull() {
        int totalRows = 100;
        byte[] fullData = makeFullData(totalRows);
        StructuredFragmentMeta fullMeta = makeFullMeta(totalRows);

        int[] rowIndex = {2, 50, 99};
        byte[] partialData = new byte[3 * ENTRY_SIZE];
        partialData[0] = (byte) (3 | 0x80); partialData[1] = (byte) 200;
        partialData[5] = (byte) (3 | 0x80); partialData[6] = (byte) 150;
        partialData[10] = (byte) (3 | 0x80); partialData[11] = (byte) 99;

        PartialFragmentMeta pmeta = new PartialFragmentMeta(
            totalRows, 3L, FragmentState.NEW, 0L, rowIndex, null);
        PartialFragmentDecoded partial = new PartialFragmentDecoded(pmeta, partialData);

        byte[] merged = FileFragmentStore.mergePartialIntoFull(fullData, partial, fullMeta);

        assertEquals(totalRows * ENTRY_SIZE, merged.length);
        assertEquals((byte) 200, merged[2 * ENTRY_SIZE + 1]);
        assertEquals((byte) 150, merged[50 * ENTRY_SIZE + 1]);
        assertEquals((byte) 99, merged[99 * ENTRY_SIZE + 1]);
        assertEquals((byte) 1, merged[0 * ENTRY_SIZE + 1]); // row 0 unchanged
        assertEquals((byte) 98, merged[97 * ENTRY_SIZE + 1]); // row 97 unchanged
    }

    @Test
    void testSavePartialOnEmpty(@TempDir Path baseDir) throws Exception {
        FileFragmentStore store = new FileFragmentStore(baseDir);
        FragmentId id = makeId();

        // No existing full fragment — save partial directly
        int[] rowIndex = {0, 3};
        byte[] partialData = new byte[2 * ENTRY_SIZE];
        partialData[0] = 3;
        partialData[1] = (byte) 10;
        partialData[5] = 3;
        partialData[6] = (byte) 30;

        PartialFragmentMeta pmeta = new PartialFragmentMeta(
            5L, 2L, FragmentState.NEW, 0L, rowIndex, null);
        byte[] pfragBytes = PartialFragmentPayload.encode(pmeta, partialData);

        store.save(Fragment.uncompressed(id, pfragBytes));

        // The store should have written something (merged result)
        assertTrue(store.exists(id));
    }
}
