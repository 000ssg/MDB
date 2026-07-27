package ssg.mdb.compression;

import ssg.mdb.api.CompressionAlgorithm;
import ssg.mdb.api.CompressionCodec;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.util.Random;
import static org.assertj.core.api.Assertions.*;

class CompressionRoundTripTest {

    @ParameterizedTest
    @EnumSource(CompressionAlgorithm.class)
    void testRoundTrip(CompressionAlgorithm algo) throws Exception {
        CompressionCodec codec = CompressionCodecFactory.forAlgorithm(algo);
        byte[] original = new byte[64 * 1024];
        new Random(42).nextBytes(original);
        byte[] compressed = codec.compress(original);
        byte[] restored = codec.decompress(compressed, original.length);
        assertThat(restored).isEqualTo(original);
    }

    @ParameterizedTest
    @EnumSource(CompressionAlgorithm.class)
    void testCompressionReducesSize(CompressionAlgorithm algo) throws Exception {
        CompressionCodec codec = CompressionCodecFactory.forAlgorithm(algo);
        byte[] data = new byte[64 * 1024]; // all zeros — highly compressible
        byte[] compressed = codec.compress(data);
        assertThat(compressed.length).isLessThan(data.length);
    }
}
