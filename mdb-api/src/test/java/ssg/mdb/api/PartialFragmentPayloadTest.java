package ssg.mdb.api;

import org.junit.jupiter.api.Test;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentDecoded;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentMeta;
import ssg.mdb.api.StructuredFragmentMeta.FragmentState;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class PartialFragmentPayloadTest {

    @Test
    void testEncodeDecode() {
        int[] rowIndex = {5, 10, 15};
        byte[] rowFlags = new byte[]{0x33}; // 2 nibbles; partial has 3 rows so 2 bytes needed
        byte[] rowFlagsAllThree = new byte[2]; // ceil(3/2)=2
        StructuredFragmentMeta.setRowFlag(rowFlagsAllThree, 0, StructuredFragmentMeta.FLAG_HAS_VALUE);
        StructuredFragmentMeta.setRowFlag(rowFlagsAllThree, 1, StructuredFragmentMeta.FLAG_HAS_VALUE);
        StructuredFragmentMeta.setRowFlag(rowFlagsAllThree, 2, StructuredFragmentMeta.FLAG_HAS_VALUE);

        // 3 rows × 5 bytes per entry (1 flag + 4 value)
        byte[] data = new byte[3 * 5];
        data[0] = 3; data[1] = 10; data[2] = 20; data[3] = 30; data[4] = 40;
        data[5] = 3; data[6] = 11; data[7] = 21; data[8] = 31; data[9] = 41;
        data[10] = 3; data[11] = 12; data[12] = 22; data[13] = 32; data[14] = 42;

        PartialFragmentMeta meta = new PartialFragmentMeta(
            100L, 3L, FragmentState.NEW, 999999L, rowIndex, rowFlagsAllThree);

        byte[] encoded = PartialFragmentPayload.encode(meta, data);
        assertTrue(PartialFragmentPayload.isPartial(encoded));

        PartialFragmentDecoded decoded = PartialFragmentPayload.decode(encoded);
        assertNotNull(decoded);
        assertEquals(100L, decoded.meta().fullRowCount());
        assertEquals(3L, decoded.meta().partialCount());
        assertEquals(FragmentState.NEW, decoded.meta().state());
        assertEquals(999999L, decoded.meta().lastChangeMs());
        assertArrayEquals(rowIndex, decoded.meta().rowIndex());
        assertArrayEquals(data, decoded.data());
    }

    @Test
    void testIsPartial() {
        // Bytes starting with PFRAG_MAGIC → isPartial = true
        byte[] pfragBytes = new byte[16];
        ByteBuffer.wrap(pfragBytes).order(ByteOrder.LITTLE_ENDIAN).putLong(PartialFragmentPayload.PFRAG_MAGIC);
        assertTrue(PartialFragmentPayload.isPartial(pfragBytes));

        // Bytes starting with STRUCT_MAGIC → isPartial = false
        byte[] sfragBytes = new byte[16];
        ByteBuffer.wrap(sfragBytes).order(ByteOrder.LITTLE_ENDIAN).putLong(StructuredPayload.STRUCT_MAGIC);
        assertFalse(PartialFragmentPayload.isPartial(sfragBytes));

        // Null / short → false
        assertFalse(PartialFragmentPayload.isPartial(null));
        assertFalse(PartialFragmentPayload.isPartial(new byte[4]));
    }

    @Test
    void testRoundTripPreservesRowIndex() {
        // Verify rowIndex array is faithfully round-tripped
        int[] rowIndex = {0, 100, 999, Integer.MAX_VALUE / 2};
        PartialFragmentMeta meta = new PartialFragmentMeta(
            1000L, 4L, FragmentState.DELETED, 12345L, rowIndex, null);
        byte[] data = new byte[4 * 5]; // 4 rows × 5 bytes
        byte[] encoded = PartialFragmentPayload.encode(meta, data);
        PartialFragmentDecoded decoded = PartialFragmentPayload.decode(encoded);
        assertArrayEquals(rowIndex, decoded.meta().rowIndex());
        assertEquals(FragmentState.DELETED, decoded.meta().state());
        assertEquals(1000L, decoded.meta().fullRowCount());
    }
}
