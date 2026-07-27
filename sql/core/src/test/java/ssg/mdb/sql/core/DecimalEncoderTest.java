package ssg.mdb.sql.core;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.ByteSlice;
import ssg.mdb.api.ColumnType;
import ssg.mdb.api.ColumnValueEncoder;

import java.math.BigDecimal;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.*;

@Tag("unit")
class DecimalEncoderTest {

    private byte[] encode(BigDecimal value) {
        int size = ColumnValueEncoder.encodedSize(ColumnType.DECIMAL, value);
        byte[] buf = new byte[size];
        ColumnValueEncoder.encodeInto(new ByteSlice(buf), ColumnType.DECIMAL, value);
        return buf;
    }

    private BigDecimal decode(byte[] encoded) {
        return (BigDecimal) ColumnValueEncoder.decodeFrom(new ByteSlice(encoded), ColumnType.DECIMAL, encoded.length);
    }

    @Test
    void positiveRoundTrip() {
        BigDecimal val = new BigDecimal("12345.67");
        assertThat(decode(encode(val))).isEqualByComparingTo(val);
    }

    @Test
    void negativeRoundTrip() {
        BigDecimal val = new BigDecimal("-9876.543");
        assertThat(decode(encode(val))).isEqualByComparingTo(val);
    }

    @Test
    void zeroRoundTrip() {
        BigDecimal val = BigDecimal.ZERO;
        assertThat(decode(encode(val))).isEqualByComparingTo(val);
    }

    @Test
    void orderingNegativeLessThanZeroLessThanPositive() {
        byte[] neg = encode(new BigDecimal("-1.0"));
        byte[] zero = encode(BigDecimal.ZERO);
        byte[] pos = encode(new BigDecimal("1.0"));

        assertThat(Arrays.compareUnsigned(neg, zero)).isLessThan(0);
        assertThat(Arrays.compareUnsigned(zero, pos)).isLessThan(0);
        assertThat(Arrays.compareUnsigned(neg, pos)).isLessThan(0);
    }

    @Test
    void orderingAmongPositives() {
        byte[] small = encode(new BigDecimal("1.0"));
        byte[] large = encode(new BigDecimal("2.0"));
        assertThat(Arrays.compareUnsigned(small, large)).isLessThan(0);
    }

    @Test
    void orderingAmongNegatives() {
        byte[] moreNeg = encode(new BigDecimal("-2.0"));
        byte[] lessNeg = encode(new BigDecimal("-1.0"));
        assertThat(Arrays.compareUnsigned(moreNeg, lessNeg)).isLessThan(0);
    }

    @Test
    void decimal10_2RoundTrip() {
        BigDecimal val = new BigDecimal("9999999.99");
        assertThat(decode(encode(val))).isEqualByComparingTo(val);
    }

    @Test
    void encodeDecodeViaColumnValueEncoder() {
        BigDecimal val = new BigDecimal("3.14159");
        byte[] encoded = ColumnValueEncoder.encode(val, ColumnType.DECIMAL);
        BigDecimal decoded = (BigDecimal) ColumnValueEncoder.decode(encoded, ColumnType.DECIMAL);
        assertThat(decoded).isEqualByComparingTo(val);
    }
}
