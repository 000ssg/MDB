package ssg.mdb.sql.server;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.*;

@Tag("unit")
class RowIdEncoderTest {

    @ParameterizedTest
    @ValueSource(ints = {16, 32, 48})
    void encodeDecodeRoundTrip(int rowBits) {
        long fragId  = 7L;
        long rowIdx  = 42L;
        long rowId   = RowIdEncoder.encode(fragId, rowIdx, rowBits);
        assertThat(RowIdEncoder.fragmentId(rowId, rowBits)).isEqualTo(fragId);
        assertThat(RowIdEncoder.rowIndex(rowId, rowBits)).isEqualTo(rowIdx);
    }

    @Test
    void encodeDecodeLargeValues() {
        int rowBits = 32;
        long fragId  = 0xFFFFL;
        long rowIdx  = 0xFFFFL;
        long rowId   = RowIdEncoder.encode(fragId, rowIdx, rowBits);
        assertThat(RowIdEncoder.fragmentId(rowId, rowBits)).isEqualTo(fragId);
        assertThat(RowIdEncoder.rowIndex(rowId, rowBits)).isEqualTo(rowIdx);
    }

    @Test
    void rowBits16() {
        int rowBits = 16;
        long fragId = 5L;
        long rowIdx = 1000L;
        long rowId  = RowIdEncoder.encode(fragId, rowIdx, rowBits);
        assertThat(RowIdEncoder.fragmentId(rowId, rowBits)).isEqualTo(fragId);
        assertThat(RowIdEncoder.rowIndex(rowId, rowBits)).isEqualTo(rowIdx);
    }

    @Test
    void zeroFragmentZeroRow() {
        int rowBits = 32;
        long rowId = RowIdEncoder.encode(0L, 0L, rowBits);
        assertThat(RowIdEncoder.fragmentId(rowId, rowBits)).isEqualTo(0L);
        assertThat(RowIdEncoder.rowIndex(rowId, rowBits)).isEqualTo(0L);
    }
}
