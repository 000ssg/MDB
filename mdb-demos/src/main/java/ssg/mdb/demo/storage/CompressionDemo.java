package ssg.mdb.demo.storage;

import ssg.mdb.api.*;
import ssg.mdb.compression.CompressionCodecFactory;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Demonstrates MDB compression codecs: LZ4 (fastest), Snappy (balanced),
 * and ZSTD (best ratio). Shows compression/decompression of sample data.
 */
public final class CompressionDemo {

    private CompressionDemo() {}

    public static void main(String[] args) throws Exception {
        System.out.println("--- MDB Compression Demo ---");

        // Sample data: 100 rows of column data (4 bytes per row = 400 bytes)
        int rowSize = 4;
        int rowCount = 100;
        byte[] rawData = new byte[rowSize * rowCount];
        for (int i = 0; i < rawData.length; i++) {
            rawData[i] = (byte) (i % 256);
        }

        System.out.println("\nOriginal data: " + rawData.length + " bytes (" + rowCount + " rows × " + rowSize + " bytes)");

        // Find dependency jars from Gradle caches
        List<File> jars = findGradleJars();

        // ── LZ4 — fastest decompression ──
        try {
            demoCodec(CompressionAlgorithm.LZ4, rawData, jars);
        } catch (Exception e) {
            System.out.println("  LZ4:  ⚠ Native library not available (lz4-java jar not on classpath)");
        }

        // ── Snappy — balanced speed/size ──
        try {
            demoCodec(CompressionAlgorithm.SNAPPY, rawData, jars);
        } catch (Exception e) {
            System.out.println("  Snappy: ⚠ Native library not available (snappy-java jar not on classpath)");
        }

        // ── ZSTD — best compression ratio ──
        try {
            demoCodec(CompressionAlgorithm.ZSTD, rawData, jars);
        } catch (Exception e) {
            System.out.println("  ZSTD: ⚠ Native library not available (zstd-jni jar not on classpath)");
        }

        System.out.println("\n✓ Codec selection is configurable per-table via MdbConfig.compressionMode");
        System.out.println("\n✓ Compression demo completed.");
    }

    private static void demoCodec(CompressionAlgorithm algo, byte[] data, List<File> jars) throws Exception {
        var codec = CompressionCodecFactory.forAlgorithm(algo);
        long t0 = System.nanoTime();
        byte[] compressed = codec.compress(data);
        long compressTime = System.nanoTime() - t0;

        t0 = System.nanoTime();
        byte[] decompressed = codec.decompress(compressed, data.length);
        long decompressTime = System.nanoTime() - t0;

        double ratio = (double) compressed.length / data.length * 100;
        boolean matches = java.util.Arrays.equals(data, decompressed);

        System.out.printf("  %-6s: %5d → %5d bytes (%5.1f%%)  compress: %dµs  decompress: %dµs  %s%n",
                algo, data.length, compressed.length, ratio,
                compressTime / 1000, decompressTime / 1000,
                matches ? "✓ verified" : "✗ MISMATCH");
    }

    /** Find JAR dependencies from Gradle cache directories. */
    private static List<File> findGradleJars() {
        List<File> result = new ArrayList<>();
        String home = System.getProperty("user.home");
        Path cacheDir = Path.of(home, ".gradle/caches/modules-2/files-2.1");
        if (!Files.exists(cacheDir)) return result;
        try (Stream<Path> walk = Files.walk(cacheDir)) {
            walk.filter(p -> p.toString().endsWith(".jar"))
                .filter(p -> {
                    String s = p.toString().toLowerCase();
                    return s.contains("lz4") || s.contains("snappy") || s.contains("zstd");
                })
                .forEach(p -> result.add(p.toFile()));
        } catch (Exception ignored) {}
        return result;
    }

    public static void runDemo() throws Exception { main(new String[0]); }
}
