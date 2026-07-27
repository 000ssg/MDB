package ssg.mdb.api;


/**
 * Encodes typed values into comparable binary form and decodes them back.
 *
 * <p>The comparable encoding ensures {@code Arrays.compareUnsigned} on the encoded bytes
 * gives the same order as the natural type order. Used for StructuredFragmentMeta min/max.
 *
 * <table>
 *   <tr><th>Type</th><th>Encoding</th></tr>
 *   <tr><td>BOOLEAN</td><td>1 byte: 0x00=false, 0x01=true</td></tr>
 *   <tr><td>BYTE</td><td>1 byte signed (two's complement)</td></tr>
 *   <tr><td>CHAR</td><td>2 bytes BE unsigned (UTF-16 code unit)</td></tr>
 *   <tr><td>INT</td><td>4 bytes BE, XOR 0x80000000 (makes comparable)</td></tr>
 *   <tr><td>LONG</td><td>8 bytes BE, XOR 0x8000000000000000L (makes comparable)</td></tr>
 *   <tr><td>DOUBLE</td><td>8 bytes IEEE 754, bit-flip for sign, flip all for negative (comparable sort)</td></tr>
 *   <tr><td>TEXT</td><td>UTF-8 bytes, no null terminator</td></tr>
 *   <tr><td>REFERENCE</td><td>8 bytes BE, XOR 0x8000000000000000L</td></tr>
 *   <tr><td>BYTE_ARRAY</td><td>raw bytes</td></tr>
 * </table>
 */
public final class ColumnValueEncoder {

    private ColumnValueEncoder() {}

    /**
     * Returns the number of bytes needed to encode {@code value} of {@code type}.
     * Returns 0 for null values.
     */
    public static int encodedSize(ColumnType type, Object value) {
        if (value == null) return 0;
        return switch (type) {
            case BOOLEAN, BYTE -> 1;
            case CHAR -> 2;
            case INT -> 4;
            case LONG, DOUBLE, REFERENCE -> 8;
            case TEXT -> ((String) value).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            case BYTE_ARRAY -> ((byte[]) value).length;
            case DECIMAL -> {
                java.math.BigDecimal bd = (java.math.BigDecimal) value;
                if (bd.signum() == 0) yield 1 + 4; // sign + scale, no magnitude bytes
                byte[] unscaled = bd.unscaledValue().abs().toByteArray();
                // strip leading zero byte that BigInteger.toByteArray() adds for sign
                int start = 0;
                while (start < unscaled.length - 1 && unscaled[start] == 0) start++;
                yield 1 + 4 + (unscaled.length - start); // sign + scale + magnitude
            }
        };
    }

    /**
     * Encode {@code value} into {@code out} at its current offset.
     * Advances {@code out.offset} by the number of bytes written.
     * If value is null, nothing is written.
     */
    public static void encodeInto(ByteSlice out, ColumnType type, Object value) {
        if (value == null) return;
        switch (type) {
            case BOOLEAN -> out.putByte(((Boolean) value) ? (byte) 1 : (byte) 0);
            case BYTE    -> out.putByte(((Number) value).byteValue());
            case CHAR    -> {
                char c = (value instanceof Character ch) ? ch : (char)((Number) value).intValue();
                out.putShortBE((short) c);
            }
            case INT -> {
                int v = ((Number) value).intValue() ^ 0x80000000;
                out.putIntBE(v);
            }
            case LONG, REFERENCE -> {
                long v = ((Number) value).longValue() ^ Long.MIN_VALUE;
                out.putLongBE(v);
            }
            case DOUBLE -> {
                long bits = Double.doubleToRawLongBits(((Number) value).doubleValue());
                if ((bits & Long.MIN_VALUE) != 0) {
                    bits = ~bits;
                } else {
                    bits ^= Long.MIN_VALUE;
                }
                out.putLongBE(bits);
            }
            case TEXT -> {
                byte[] bytes = ((String) value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                out.putBytes(bytes);
            }
            case BYTE_ARRAY -> out.putBytes((byte[]) value);
            case DECIMAL -> {
                java.math.BigDecimal bd = (java.math.BigDecimal) value;
                int signum = bd.signum();
                // sign byte: 0x00=negative, 0x80=zero, 0xFF=positive
                byte signByte = (signum < 0) ? (byte) 0x00 : (signum == 0) ? (byte) 0x80 : (byte) 0xFF;
                out.putByte(signByte);
                // comparable scale: XOR 0x80000000 so that larger scale sorts higher
                out.putIntBE(bd.scale() ^ 0x80000000);
                if (signum != 0) {
                    byte[] unscaled = bd.unscaledValue().abs().toByteArray();
                    // strip leading 0 byte that BigInteger.toByteArray() may prepend for sign
                    int start = 0;
                    while (start < unscaled.length - 1 && unscaled[start] == 0) start++;
                    byte[] mag = (start == 0) ? unscaled : java.util.Arrays.copyOfRange(unscaled, start, unscaled.length);
                    if (signum < 0) {
                        // complement for correct ordering of negative values
                        byte[] comp = new byte[mag.length];
                        for (int i = 0; i < mag.length; i++) comp[i] = (byte)(~mag[i]);
                        out.putBytes(comp);
                    } else {
                        out.putBytes(mag);
                    }
                }
            }
        }
    }

    /**
     * Decode a value of {@code type} from {@code in}, reading exactly {@code valueLen} bytes.
     * Advances {@code in.offset} by {@code valueLen}.
     * Returns null if {@code valueLen} is 0.
     */
    public static Object decodeFrom(ByteSlice in, ColumnType type, int valueLen) {
        if (valueLen == 0) return null;
        return switch (type) {
            case BOOLEAN -> in.readByte() != 0;
            case BYTE    -> in.readByte();
            case CHAR    -> (char)(in.readShortBE() & 0xFFFF);
            case INT     -> { int v = in.readIntBE(); yield v ^ 0x80000000; }
            case LONG, REFERENCE -> { long v = in.readLongBE(); yield v ^ Long.MIN_VALUE; }
            case DOUBLE  -> {
                long bits = in.readLongBE();
                if ((bits & Long.MIN_VALUE) != 0) {
                    bits ^= Long.MIN_VALUE;
                } else {
                    bits = ~bits;
                }
                yield Double.longBitsToDouble(bits);
            }
            case TEXT -> new String(in.readBytes(valueLen), java.nio.charset.StandardCharsets.UTF_8);
            case BYTE_ARRAY -> in.readBytes(valueLen);
            case DECIMAL -> {
                byte signByte = in.readByte();
                int scale = in.readIntBE() ^ 0x80000000;
                int magLen = valueLen - 5; // 1 sign + 4 scale
                if (magLen <= 0) yield java.math.BigDecimal.ZERO.setScale(scale);
                byte[] mag = in.readBytes(magLen);
                int signum;
                if (signByte == (byte) 0x00) {
                    signum = -1;
                    // un-complement
                    for (int i = 0; i < mag.length; i++) mag[i] = (byte)(~mag[i]);
                } else if (signByte == (byte) 0x80) {
                    signum = 0;
                } else {
                    signum = 1;
                }
                // prepend 0x00 to ensure positive interpretation by BigInteger
                byte[] bigIntBytes = new byte[mag.length + 1];
                bigIntBytes[0] = 0;
                System.arraycopy(mag, 0, bigIntBytes, 1, mag.length);
                java.math.BigInteger unscaled = new java.math.BigInteger(bigIntBytes);
                if (signum < 0) unscaled = unscaled.negate();
                yield new java.math.BigDecimal(unscaled, scale);
            }
        };
    }

    /**
     * Encode a value to its comparable binary representation.
     * Throws {@link IllegalArgumentException} if {@code value} is {@link NoValue#INSTANCE}.
     */
    public static byte[] encode(Object value, ColumnType type) {
        if (value instanceof NoValue) {
            throw new IllegalArgumentException("NO_VALUE must be handled before encoding");
        }
        if (value == null) return new byte[0];
        int sz = encodedSize(type, value);
        byte[] buf = new byte[sz];
        encodeInto(new ByteSlice(buf), type, value);
        return buf;
    }

    /** Decode a comparable binary representation back to a typed value. */
    public static Object decode(byte[] encoded, ColumnType type) {
        if (encoded == null || encoded.length == 0) return null;
        return decodeFrom(new ByteSlice(encoded), type, encoded.length);
    }
}
