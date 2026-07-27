package ssg.mdb.compression;

import net.jpountz.lz4.LZ4Compressor;
import net.jpountz.lz4.LZ4Factory;
import net.jpountz.lz4.LZ4SafeDecompressor;
import ssg.mdb.api.CompressionCodec;
import ssg.mdb.api.MdbCompressionException;

public class Lz4CompressionCodec implements CompressionCodec {

    private static final LZ4Factory FACTORY = LZ4Factory.fastestInstance();
    private final LZ4Compressor compressor = FACTORY.fastCompressor();
    private final LZ4SafeDecompressor decompressor = FACTORY.safeDecompressor();

    @Override
    public byte[] compress(byte[] data) throws MdbCompressionException {
        try {
            int maxLen = compressor.maxCompressedLength(data.length);
            byte[] buf = new byte[maxLen + 4];
            buf[0] = (byte)(data.length >> 24);
            buf[1] = (byte)(data.length >> 16);
            buf[2] = (byte)(data.length >> 8);
            buf[3] = (byte)data.length;
            int compressedLen = compressor.compress(data, 0, data.length, buf, 4, maxLen);
            byte[] result = new byte[4 + compressedLen];
            System.arraycopy(buf, 0, result, 0, result.length);
            return result;
        } catch (Exception e) {
            throw new MdbCompressionException("LZ4 compress failed", e);
        }
    }

    @Override
    public byte[] decompress(byte[] compressed, int originalSize) throws MdbCompressionException {
        try {
            int origLen = originalSize >= 0 ? originalSize :
                    ((compressed[0] & 0xFF) << 24) | ((compressed[1] & 0xFF) << 16) |
                    ((compressed[2] & 0xFF) << 8) | (compressed[3] & 0xFF);
            byte[] out = new byte[origLen];
            decompressor.decompress(compressed, 4, compressed.length - 4, out, 0, origLen);
            return out;
        } catch (Exception e) {
            throw new MdbCompressionException("LZ4 decompress failed", e);
        }
    }
}
