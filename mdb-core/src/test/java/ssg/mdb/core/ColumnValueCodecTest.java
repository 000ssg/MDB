package ssg.mdb.core;

import org.junit.jupiter.api.Test;
import ssg.mdb.api.StructuredFragmentMeta;

import static org.junit.jupiter.api.Assertions.*;
import static ssg.mdb.core.ColumnValueCodec.*;

/**
 * Tests for the new fragment flag encoding:
 *   bit 7 = modified, bits 2-0 = value state (0=NO_VALUE, 1=NULL, 2=DEFAULT, 3=HAS_VALUE).
 */
class ColumnValueCodecTest {

    // ── flag helper tests ─────────────────────────────────────────────────────

    @Test
    void testValueStateExtraction() {
        assertEquals(FLAG_NO_VALUE,  valueState((byte) 0x00));
        assertEquals(FLAG_NULL,      valueState((byte) 0x01));
        assertEquals(FLAG_DEFAULT,   valueState((byte) 0x02));
        assertEquals(FLAG_HAS_VALUE, valueState((byte) 0x03));
        // modified bit must not affect value state
        assertEquals(FLAG_NO_VALUE,  valueState((byte) 0x80));
        assertEquals(FLAG_HAS_VALUE, valueState((byte) 0x83));
    }

    @Test
    void testIsModified() {
        assertFalse(isModified((byte) 0x00));
        assertFalse(isModified((byte) 0x03));
        assertTrue(isModified((byte) 0x80));
        assertTrue(isModified((byte) 0x83));
    }

    @Test
    void testMakeFlag() {
        assertEquals((byte) 0x00, makeFlag(FLAG_NO_VALUE,  false));
        assertEquals((byte) 0x01, makeFlag(FLAG_NULL,      false));
        assertEquals((byte) 0x02, makeFlag(FLAG_DEFAULT,   false));
        assertEquals((byte) 0x03, makeFlag(FLAG_HAS_VALUE, false));
        assertEquals((byte) 0x80, makeFlag(FLAG_NO_VALUE,  true));
        assertEquals((byte) 0x83, makeFlag(FLAG_HAS_VALUE, true));
    }

    @Test
    void testModifiedBitPreservedAfterMakeFlag() {
        byte flag = makeFlag(FLAG_HAS_VALUE, true);
        assertTrue(isModified(flag));
        assertEquals(FLAG_HAS_VALUE, valueState(flag));
    }

    // ── StructuredFragmentMeta nibble helpers ─────────────────────────────────

    @Test
    void testNibbleValueState() {
        assertEquals(StructuredFragmentMeta.FLAG_NO_VALUE,
                StructuredFragmentMeta.valueState(StructuredFragmentMeta.FLAG_NO_VALUE));
        assertEquals(StructuredFragmentMeta.FLAG_DEFAULT,
                StructuredFragmentMeta.valueState(StructuredFragmentMeta.FLAG_DEFAULT));
        assertEquals(StructuredFragmentMeta.FLAG_HAS_VALUE,
                StructuredFragmentMeta.valueState(
                        StructuredFragmentMeta.FLAG_HAS_VALUE | StructuredFragmentMeta.MODIFIED_BIT_NIBBLE));
    }

    @Test
    void testNibbleModifiedBit() {
        int nibble = StructuredFragmentMeta.makeNibble(StructuredFragmentMeta.FLAG_HAS_VALUE, true);
        assertTrue(StructuredFragmentMeta.isModified(nibble));
        assertEquals(StructuredFragmentMeta.FLAG_HAS_VALUE,
                StructuredFragmentMeta.valueState(nibble));
    }

    @Test
    void testNibbleDefaultStateRoundTrip() {
        // Encode DEFAULT with modified=false into row flags array
        byte[] flags = new byte[1]; // holds 2 rows
        StructuredFragmentMeta.setRowFlag(flags, 0,
                StructuredFragmentMeta.makeNibble(StructuredFragmentMeta.FLAG_DEFAULT, false));
        StructuredFragmentMeta.setRowFlag(flags, 1,
                StructuredFragmentMeta.makeNibble(StructuredFragmentMeta.FLAG_HAS_VALUE, true));

        // Build a StructuredFragmentMeta and read back
        var meta = new StructuredFragmentMeta(
                null, null, 2, 0, 0, 0, 0,
                StructuredFragmentMeta.FragmentState.NEW, 0L, flags);

        int nibble0 = meta.rowFlag(0);
        assertEquals(StructuredFragmentMeta.FLAG_DEFAULT,
                StructuredFragmentMeta.valueState(nibble0));
        assertFalse(StructuredFragmentMeta.isModified(nibble0));

        int nibble1 = meta.rowFlag(1);
        assertEquals(StructuredFragmentMeta.FLAG_HAS_VALUE,
                StructuredFragmentMeta.valueState(nibble1));
        assertTrue(StructuredFragmentMeta.isModified(nibble1));
    }

    @Test
    void testSetRowFlagLowNibble() {
        byte[] flags = new byte[1];
        StructuredFragmentMeta.setRowFlag(flags, 0, StructuredFragmentMeta.FLAG_NULL);
        assertEquals(StructuredFragmentMeta.FLAG_NULL, flags[0] & 0x0F);
        assertEquals(0, (flags[0] >> 4) & 0x0F); // high nibble untouched
    }

    @Test
    void testSetRowFlagHighNibble() {
        byte[] flags = new byte[1];
        StructuredFragmentMeta.setRowFlag(flags, 1, StructuredFragmentMeta.FLAG_HAS_VALUE);
        assertEquals(0, flags[0] & 0x0F); // low nibble untouched
        assertEquals(StructuredFragmentMeta.FLAG_HAS_VALUE, (flags[0] >> 4) & 0x0F);
    }

    // ── flag constant sanity checks ───────────────────────────────────────────

    @Test
    void testFlagConstantValues() {
        assertEquals(0, FLAG_NO_VALUE  & 0xFF);
        assertEquals(1, FLAG_NULL      & 0xFF);
        assertEquals(2, FLAG_DEFAULT   & 0xFF);
        assertEquals(3, FLAG_HAS_VALUE & 0xFF);
        assertEquals(0x80, MODIFIED_BIT & 0xFF);
    }
}
