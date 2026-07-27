package ssg.mdb.compression;

import com.github.luben.zstd.Zstd;
import ssg.mdb.api.CompressionCodec;
import ssg.mdb.api.MdbCompressionException;

public class ZstdCompressionCodec implements CompressionCodec {

    private final int level;

    public ZstdCompressionCodec() { this(3); }
    public ZstdCompressionCodec(int level) { this.level = level; }

    @Override
    public byte[] compress(byte[] data) throws MdbCompressionException {
        try {
            byte[] compressed = Zstd.compress(data, level);
            byte[] result = new byte[4 + compressed.length];
            result[0] = (byte)(data.length >> 24);
            result[1] = (byte)(data.length >> 16);
            result[2] = (byte)(data.length >> 8);
            result[3] = (byte)data.length;
            System.arraycopy(compressed, 0, result, 4, compressed.length);
            return result;
        } catch (Exception e) {
            throw new MdbCompressionException("ZSTD compress failed", e);
        }
    }

    @Override
    public byte[] decompress(byte[] compressed, int originalSize) throws MdbCompressionException {
        try {
            int origLen = originalSize >= 0 ? originalSize :
                    ((compressed[0] & 0xFF) << 24) | ((compressed[1] & 0xFF) << 16) |
                    ((compressed[2] & 0xFF) << 8) | (compressed[3] & 0xFF);
            byte[] payload = new byte[compressed.length - 4];
            System.arraycopy(compressed, 4, payload, 0, payload.length);
            return Zstd.decompress(payload, origLen);
        } catch (Exception e) {
            throw new MdbCompressionException("ZSTD decompress failed", e);
        }
    }
}
