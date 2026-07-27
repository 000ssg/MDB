package ssg.mdb.compression;

import ssg.mdb.api.CompressionAlgorithm;
import ssg.mdb.api.CompressionCodec;

public final class CompressionCodecFactory {
    private CompressionCodecFactory() {}

    public static CompressionCodec forAlgorithm(CompressionAlgorithm algorithm) {
        return switch (algorithm) {
            case LZ4 -> new Lz4CompressionCodec();
            case SNAPPY -> new SnappyCompressionCodec();
            case ZSTD -> new ZstdCompressionCodec();
        };
    }
}
