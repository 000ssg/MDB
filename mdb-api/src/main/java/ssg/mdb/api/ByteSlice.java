package ssg.mdb.api;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * A lightweight view over a region of a byte array: [offset, offset+length).
 * Zero-copy — does not allocate a new array.
 *
 * <p>Use as a sliding window: advance the offset with {@link #advance(int)} after
 * consuming bytes, or write sequential fields with {@link #putByte}, {@link #putInt}, etc.
 */
public final class ByteSlice {
    public final byte[] buf;
    public int offset;
    public final int end;   // exclusive end of the original region

    public ByteSlice(byte[] buf, int offset, int length) {
        this.buf = buf;
        this.offset = offset;
        this.end = offset + length;
    }

    public ByteSlice(byte[] buf) { this(buf, 0, buf.length); }

    public int remaining()           { return end - offset; }
    public boolean hasRemaining()    { return offset < end; }

    // --- read ---
    public byte  readByte()          { return buf[offset++]; }
    public int   readUByte()         { return buf[offset++] & 0xFF; }
    public short readShortBE()       { short v = (short)(((buf[offset]&0xFF)<<8)|(buf[offset+1]&0xFF)); offset+=2; return v; }
    public int   readIntBE()         { int v = ((buf[offset]&0xFF)<<24)|((buf[offset+1]&0xFF)<<16)|((buf[offset+2]&0xFF)<<8)|(buf[offset+3]&0xFF); offset+=4; return v; }
    public long  readLongBE()        { long hi=readIntBE()&0xFFFFFFFFL; long lo=readIntBE()&0xFFFFFFFFL; return (hi<<32)|lo; }
    public int   readIntLE()         { int v = (buf[offset]&0xFF)|((buf[offset+1]&0xFF)<<8)|((buf[offset+2]&0xFF)<<16)|((buf[offset+3]&0xFF)<<24); offset+=4; return v; }
    public long  readLongLE()        { long lo=readIntLE()&0xFFFFFFFFL; long hi=readIntLE()&0xFFFFFFFFL; return lo|(hi<<32); }
    public void  readBytes(byte[] dst, int dstOff, int len) { System.arraycopy(buf,offset,dst,dstOff,len); offset+=len; }
    public byte[] readBytes(int len) { byte[] out=new byte[len]; readBytes(out,0,len); return out; }

    // --- write ---
    public void  putByte(byte v)     { buf[offset++] = v; }
    public void  putShortBE(short v) { buf[offset]=(byte)(v>>8); buf[offset+1]=(byte)v; offset+=2; }
    public void  putIntBE(int v)     { buf[offset]=(byte)(v>>24); buf[offset+1]=(byte)(v>>16); buf[offset+2]=(byte)(v>>8); buf[offset+3]=(byte)v; offset+=4; }
    public void  putLongBE(long v)   { putIntBE((int)(v>>32)); putIntBE((int)v); }
    public void  putIntLE(int v)     { buf[offset]=(byte)v; buf[offset+1]=(byte)(v>>8); buf[offset+2]=(byte)(v>>16); buf[offset+3]=(byte)(v>>24); offset+=4; }
    public void  putLongLE(long v)   { putIntLE((int)v); putIntLE((int)(v>>32)); }
    public void  putBytes(byte[] src, int srcOff, int len) { System.arraycopy(src,srcOff,buf,offset,len); offset+=len; }
    public void  putBytes(byte[] src) { putBytes(src,0,src.length); }

    // --- utility ---
    public ByteSlice slice(int len)  { ByteSlice s=new ByteSlice(buf,offset,len); offset+=len; return s; }
    public void  advance(int n)      { offset+=n; }
    public void  reset(int newOffset){ offset=newOffset; }

    /** Wrap a ByteBuffer's backing array region (position → limit). */
    public static ByteSlice of(ByteBuffer bb) {
        if (bb.hasArray()) return new ByteSlice(bb.array(), bb.arrayOffset()+bb.position(), bb.remaining());
        byte[] tmp = new byte[bb.remaining()]; bb.get(tmp); return new ByteSlice(tmp);
    }
}
