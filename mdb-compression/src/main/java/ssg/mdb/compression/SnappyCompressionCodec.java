package ssg.mdb.compression;

import org.xerial.snappy.Snappy;
import ssg.mdb.api.CompressionCodec;
import ssg.mdb.api.MdbCompressionException;

public class SnappyCompressionCodec implements CompressionCodec {

    @Override
    public byte[] compress(byte[] data) throws MdbCompressionException {
        try {
            return Snappy.compress(data);
        } catch (Exception e) {
            throw new MdbCompressionException("Snappy compress failed", e);
        }
    }

    @Override
    public byte[] decompress(byte[] compressed, int originalSize) throws MdbCompressionException {
        try {
            return Snappy.uncompress(compressed);
        } catch (Exception e) {
            throw new MdbCompressionException("Snappy decompress failed", e);
        }
    }
}
