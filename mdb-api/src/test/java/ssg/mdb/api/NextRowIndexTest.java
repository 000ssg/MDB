package ssg.mdb.api;

import org.junit.jupiter.api.Test;
import ssg.mdb.api.StructuredFragmentMeta.FragmentState;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class NextRowIndexTest {

    private static StructuredFragmentMeta meta(long nextRowIndex) {
        return new StructuredFragmentMeta(
            new byte[0], new byte[0],
            10L, 10L, 0L, 0L, 0L,
            FragmentState.NEW, 1234L,
            null, nextRowIndex);
    }

    @Test
    void testNewFragmentHasZeroNextRowIndex() {
        StructuredFragmentMeta m = meta(0L);
        byte[] encoded = StructuredPayload.encode(m, new byte[0]);
        Object[] decoded = StructuredPayload.decode(encoded);
        StructuredFragmentMeta result = (StructuredFragmentMeta) decoded[0];
        assertEquals(0L, result.nextRowIndex());
    }

    @Test
    void testFullFragmentHasMinusOne() {
        StructuredFragmentMeta m = meta(-1L);
        byte[] encoded = StructuredPayload.encode(m, new byte[0]);
        Object[] decoded = StructuredPayload.decode(encoded);
        StructuredFragmentMeta result = (StructuredFragmentMeta) decoded[0];
        assertEquals(-1L, result.nextRowIndex());
    }

    @Test
    void testArbitraryNextRowIndex() {
        StructuredFragmentMeta m = meta(42L);
        byte[] encoded = StructuredPayload.encode(m, new byte[0]);
        Object[] decoded = StructuredPayload.decode(encoded);
        StructuredFragmentMeta result = (StructuredFragmentMeta) decoded[0];
        assertEquals(42L, result.nextRowIndex());
    }

    @Test
    void testBackwardCompat() {
        // Manually build an old-style sfrag without nextRowIndex
        // Use the 10-constructor (no nextRowIndex param) via old encode logic
        StructuredFragmentMeta m = new StructuredFragmentMeta(
            new byte[0], new byte[0],
            5L, 5L, 0L, 0L, 0L,
            FragmentState.NEW, 9876L,
            null); // 10-param ctor — sets nextRowIndex=0 internally

        byte[] encoded = StructuredPayload.encode(m, new byte[0]);

        // Truncate the last 8 bytes (the nextRowIndex field) to simulate an old payload
        // by re-writing header_size to the old value
        ByteBuffer buf = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN);
        buf.getLong(); // skip magic
        int oldHeaderSize = buf.getInt(8) - 8; // subtract the 8-byte nextRowIndex field
        // Rebuild a trimmed copy
        int oldPrefixEnd = 12 + oldHeaderSize;
        byte[] oldEncoded = new byte[oldPrefixEnd]; // no data
        System.arraycopy(encoded, 0, oldEncoded, 0, oldPrefixEnd);
        ByteBuffer.wrap(oldEncoded, 8, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(oldHeaderSize);

        Object[] decoded = StructuredPayload.decode(oldEncoded);
        StructuredFragmentMeta result = (StructuredFragmentMeta) decoded[0];
        assertEquals(0L, result.nextRowIndex(), "Old sfrag without nextRowIndex should default to 0");
    }
}
