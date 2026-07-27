package ssg.mdb.api;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.*;

class ByteSliceTest {

    @Test
    void remainingAndHasRemaining() {
        ByteSlice s = new ByteSlice(new byte[4]);
        assertThat(s.remaining()).isEqualTo(4);
        assertThat(s.hasRemaining()).isTrue();
        s.advance(4);
        assertThat(s.remaining()).isEqualTo(0);
        assertThat(s.hasRemaining()).isFalse();
    }

    @Test
    void readByte() {
        ByteSlice s = new ByteSlice(new byte[]{(byte) 0xFF, 1});
        assertThat(s.readByte()).isEqualTo((byte) 0xFF);
        assertThat(s.readUByte()).isEqualTo(1);
    }

    @Test
    void readWriteIntBE() {
        byte[] buf = new byte[4];
        ByteSlice w = new ByteSlice(buf);
        w.putIntBE(0x01020304);
        ByteSlice r = new ByteSlice(buf);
        assertThat(r.readIntBE()).isEqualTo(0x01020304);
    }

    @Test
    void readWriteIntLE() {
        byte[] buf = new byte[4];
        ByteSlice w = new ByteSlice(buf);
        w.putIntLE(0x01020304);
        ByteSlice r = new ByteSlice(buf);
        assertThat(r.readIntLE()).isEqualTo(0x01020304);
    }

    @Test
    void readWriteLongBE() {
        byte[] buf = new byte[8];
        ByteSlice w = new ByteSlice(buf);
        long val = 0x0102030405060708L;
        w.putLongBE(val);
        ByteSlice r = new ByteSlice(buf);
        assertThat(r.readLongBE()).isEqualTo(val);
    }

    @Test
    void readWriteLongLE() {
        byte[] buf = new byte[8];
        ByteSlice w = new ByteSlice(buf);
        long val = Long.MAX_VALUE;
        w.putLongLE(val);
        ByteSlice r = new ByteSlice(buf);
        assertThat(r.readLongLE()).isEqualTo(val);
    }

    @Test
    void readWriteShortBE() {
        byte[] buf = new byte[2];
        ByteSlice w = new ByteSlice(buf);
        w.putShortBE((short) 0x1234);
        ByteSlice r = new ByteSlice(buf);
        assertThat(r.readShortBE()).isEqualTo((short) 0x1234);
    }

    @Test
    void readWriteBytes() {
        byte[] buf = new byte[6];
        ByteSlice w = new ByteSlice(buf);
        w.putBytes(new byte[]{1, 2, 3});
        w.putBytes(new byte[]{4, 5, 6});
        ByteSlice r = new ByteSlice(buf);
        byte[] out = r.readBytes(3);
        assertThat(out).containsExactly(1, 2, 3);
        byte[] out2 = new byte[3];
        r.readBytes(out2, 0, 3);
        assertThat(out2).containsExactly(4, 5, 6);
    }

    @Test
    void slice() {
        byte[] buf = new byte[]{10, 20, 30, 40};
        ByteSlice s = new ByteSlice(buf);
        ByteSlice sub = s.slice(2);
        assertThat(sub.remaining()).isEqualTo(2);
        assertThat(sub.readByte()).isEqualTo((byte) 10);
        // main slice advanced by 2
        assertThat(s.remaining()).isEqualTo(2);
    }

    @Test
    void reset() {
        byte[] buf = new byte[]{1, 2, 3};
        ByteSlice s = new ByteSlice(buf);
        s.advance(2);
        s.reset(0);
        assertThat(s.remaining()).isEqualTo(3);
        assertThat(s.readByte()).isEqualTo((byte) 1);
    }

    @Test
    void ofByteBufferWithBackingArray() {
        ByteBuffer bb = ByteBuffer.wrap(new byte[]{5, 6, 7, 8});
        bb.position(1);
        ByteSlice s = ByteSlice.of(bb);
        assertThat(s.remaining()).isEqualTo(3);
        assertThat(s.readByte()).isEqualTo((byte) 6);
    }

    @Test
    void offsetConstructor() {
        byte[] buf = new byte[]{0, 10, 20, 30};
        ByteSlice s = new ByteSlice(buf, 1, 2); // region [10, 20]
        assertThat(s.remaining()).isEqualTo(2);
        assertThat(s.readByte()).isEqualTo((byte) 10);
        assertThat(s.readByte()).isEqualTo((byte) 20);
    }
}
