package ssg.mdb.server;

import ssg.mdb.api.CompressionAlgorithm;
import ssg.mdb.api.CompressionCodec;
import ssg.mdb.api.MdbException;
import ssg.mdb.compression.CompressionCodecFactory;

import java.util.Arrays;

/**
 * Server-side compression helpers for SERVER_SIDE compression mode.
 *
 * <p>In SERVER_SIDE mode the server owns compression:
 * <ul>
 *   <li>SAVE: client sends raw bytes → server compresses with 4-byte BE origSize prefix → stores to file.
 *   <li>LOAD: server reads file (4-byte BE origSize prefix + compressed bytes) → decompresses → sends raw to client.
 * </ul>
 *
 * <p>In CLIENT_SIDE mode the client owns compression; the server stores/retrieves bytes as-is.
 *
 * <p>The codec's own {@code compress()} output already includes the 4-byte BE origSize prefix
 * (see {@link ssg.mdb.compression.Lz4CompressionCodec} and {@code ZstdCompressionCodec}).
 * So {@link #serverCompress} simply delegates to the codec and the result is stored directly.
 * {@link #serverDecompress} extracts the origSize from the first 4 bytes and calls the codec.
 */
final class CompressionHelper {

    private CompressionHelper() {}

    /**
     * Compress raw bytes for server-side storage (SERVER_SIDE SAVE path).
     * Returns codec.compress(raw) — which includes the 4-byte BE origSize prefix.
     */
    static byte[] serverCompress(byte[] raw, CompressionCodec codec) throws MdbException {
        return codec.compress(raw);
    }

    /**
     * Decompress bytes previously stored by {@link #serverCompress} (SERVER_SIDE LOAD path).
     * The first 4 bytes are the uncompressed length (big-endian).
     */
    static byte[] serverDecompress(byte[] stored, CompressionCodec codec) throws MdbException {
        if (stored.length < 4) {
            throw new MdbException("Stored data too short to contain origSize prefix");
        }
        // 4-byte big-endian origSize (written by codec.compress)
        int origSize = ((stored[0] & 0xFF) << 24)
                     | ((stored[1] & 0xFF) << 16)
                     | ((stored[2] & 0xFF) << 8)
                     |  (stored[3] & 0xFF);
        return codec.decompress(stored, origSize);
    }

    /**
     * Resolve a codec for the given algorithm code, or null if algCode is out of range
     * (meaning no compression — store/return bytes as-is).
     */
    static CompressionCodec codecForAlgCode(int algCode) {
        CompressionAlgorithm[] values = CompressionAlgorithm.values();
        if (algCode < 0 || algCode >= values.length) return null;
        return CompressionCodecFactory.forAlgorithm(values[algCode]);
    }
}
