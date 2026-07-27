package ssg.mdb.api;

/** Compresses and decompresses raw fragment data on the Java side. */
public interface CompressionCodec {
    byte[] compress(byte[] data) throws MdbException;
    byte[] decompress(byte[] compressed, int originalSize) throws MdbException;
}
