package ssg.mdb.api;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StructuredFragmentMetaTest {

    @Test
    void rowFlagEncoding_lowNibbleIsEvenRow() {
        // row 0 = low nibble of byte 0, row 1 = high nibble of byte 0
        // New encoding: bit 3 = modified, bits 2-0 = value state
        // row0 nibble = 0x1 → NULL (not modified)
        // row1 nibble = 0xB (0b1011) → HAS_VALUE + modified
        byte[] flags = new byte[]{(byte) 0xB1};
        StructuredFragmentMeta meta = makeMeta(flags, 2);
        int n0 = meta.rowFlag(0);
        assertThat(StructuredFragmentMeta.valueState(n0)).isEqualTo(StructuredFragmentMeta.FLAG_NULL);
        assertThat(StructuredFragmentMeta.isModified(n0)).isFalse();
        int n1 = meta.rowFlag(1);
        assertThat(StructuredFragmentMeta.valueState(n1)).isEqualTo(StructuredFragmentMeta.FLAG_HAS_VALUE);
        assertThat(StructuredFragmentMeta.isModified(n1)).isTrue();
    }

    @Test
    void rowFlagEncoding_secondByte() {
        // row2 nibble = 0xB → HAS_VALUE + modified; row3 nibble = 0x3 → HAS_VALUE (not modified)
        byte[] flags = new byte[]{0x00, (byte) 0x3B};
        StructuredFragmentMeta meta = makeMeta(flags, 4);
        int n2 = meta.rowFlag(2);
        assertThat(StructuredFragmentMeta.valueState(n2)).isEqualTo(StructuredFragmentMeta.FLAG_HAS_VALUE);
        assertThat(StructuredFragmentMeta.isModified(n2)).isTrue();
        int n3 = meta.rowFlag(3);
        assertThat(StructuredFragmentMeta.valueState(n3)).isEqualTo(StructuredFragmentMeta.FLAG_HAS_VALUE);
        assertThat(StructuredFragmentMeta.isModified(n3)).isFalse();
    }

    @Test
    void rowFlagEncoding_outOfBoundsReturnsNoValue() {
        byte[] flags = new byte[]{0x00};
        StructuredFragmentMeta meta = makeMeta(flags, 2);
        assertThat(meta.rowFlag(10)).isEqualTo(StructuredFragmentMeta.FLAG_NO_VALUE);
        assertThat(meta.rowFlag(-1)).isEqualTo(StructuredFragmentMeta.FLAG_NO_VALUE);
    }

    @Test
    void rowFlagEncoding_nullFlagsReturnsNoValue() {
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{1}, new byte[]{5}, 2, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        assertThat(meta.rowFlag(0)).isEqualTo(StructuredFragmentMeta.FLAG_NO_VALUE);
    }

    @Test
    void validator_rejectsModifiedFlagsOnCommit() {
        // row1 nibble = 0xB (HAS_VALUE + modified bit set)
        byte[] flags = new byte[]{(byte) 0xB0}; // row0=0 (NO_VALUE), row1=0xB (HAS_VALUE+modified)
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{1}, new byte[]{5}, 2, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, flags);
        assertThatThrownBy(() -> StructuredFragmentValidator.validateForCommit(meta))
            .isInstanceOf(MdbException.class)
            .hasMessageContaining("MODIFIED");
    }

    @Test
    void validator_rejectsNonZeroInsertedCountOnCommit() {
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{1}, new byte[]{5}, 10, 3, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, null);
        assertThatThrownBy(() -> StructuredFragmentValidator.validateForCommit(meta))
            .isInstanceOf(MdbException.class);
    }

    @Test
    void validator_acceptsValidCommitMeta() throws MdbException {
        byte[] flags = new byte[]{(byte) 0x22}; // row0=2(NOT_CHANGED), row1=2(NOT_CHANGED)
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{1}, new byte[]{10}, 2, 0, 0, 2, 0,
            StructuredFragmentMeta.FragmentState.NEW, System.currentTimeMillis(), flags);
        StructuredFragmentValidator.validateForCommit(meta); // must not throw
    }

    @Test
    void structuredPayload_encodeDecodeRoundTrip() throws Exception {
        byte[] minVal = new byte[]{0x00, 0x01};
        byte[] maxVal = new byte[]{0x0F, (byte) 0xFF};
        byte[] flags = new byte[]{(byte) 0x22};
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            minVal, maxVal, 2L, 0L, 0L, 0L, 0L,
            StructuredFragmentMeta.FragmentState.NEW, 123456789L, flags);
        byte[] data = new byte[]{42, 43, 44};

        byte[] encoded = StructuredPayload.encode(meta, data);
        assertThat(StructuredPayload.isStructured(encoded)).isTrue();

        Object[] decoded = StructuredPayload.decode(encoded);
        StructuredFragmentMeta metaOut = (StructuredFragmentMeta) decoded[0];
        byte[] dataOut = (byte[]) decoded[1];

        assertThat(metaOut.minValue()).isEqualTo(minVal);
        assertThat(metaOut.maxValue()).isEqualTo(maxVal);
        assertThat(metaOut.countAll()).isEqualTo(2L);
        assertThat(metaOut.lastChangeMs()).isEqualTo(123456789L);
        assertThat(metaOut.rowFlags()).isEqualTo(flags);
        assertThat(dataOut).isEqualTo(data);
    }

    // ── helper ────────────────────────────────────────────────────────────────

    private static StructuredFragmentMeta makeMeta(byte[] rowFlags, long countAll) {
        return new StructuredFragmentMeta(
            new byte[]{0}, new byte[]{127}, countAll, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW, 0, rowFlags);
    }
}
