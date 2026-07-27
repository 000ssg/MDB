package ssg.mdb.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Thread-safe in-memory index mapping fragment path to its location inside a pack file.
 */
public final class PackIndex {

    public record Entry(Path packFile, long dataOffset, long dataSize) {}

    private final ConcurrentHashMap<String, Entry> index = new ConcurrentHashMap<>();

    public void register(String fragmentPath, Path packFile, long dataOffset, long dataSize) {
        index.put(fragmentPath, new Entry(packFile, dataOffset, dataSize));
    }

    public Entry lookup(String fragmentPath) {
        return index.get(fragmentPath);
    }

    public void remove(String fragmentPath) {
        index.remove(fragmentPath);
    }

    /**
     * Scan basePath recursively for {@code .pack} files and populate the index.
     * Existing entries are overwritten if found in a newer scan.
     */
    public void scanAndBuild(Path basePath) throws IOException {
        if (!Files.exists(basePath)) return;
        try (Stream<Path> walk = Files.walk(basePath)) {
            walk.filter(p -> p.toString().endsWith(".pack"))
                .forEach(packFile -> {
                    try {
                        PackFileReader reader = new PackFileReader(packFile);
                        Map<String, ssg.mdb.api.Fragment> all = reader.loadAll();
                        // Re-read to get offsets from index entries
                        indexPackFile(packFile);
                    } catch (IOException e) {
                        // Skip corrupt pack files
                    }
                });
        }
    }

    private void indexPackFile(Path packFile) throws IOException {
        try (var ch = java.nio.channels.FileChannel.open(packFile, java.nio.file.StandardOpenOption.READ)) {
            java.nio.ByteBuffer hdr = java.nio.ByteBuffer.allocate(PackFormat.HEADER_SIZE)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            ch.read(hdr, 0);
            hdr.flip();
            if (hdr.getLong(0) != PackFormat.MAGIC) return;
            int count = hdr.getInt(12);

            int indexSize = PackFormat.HEADER_SIZE + count * PackFormat.ENTRY_SIZE;
            java.nio.ByteBuffer full = java.nio.ByteBuffer.allocate(indexSize)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            ch.read(full, 0);
            full.flip();

            long dataSectionStart = indexSize;

            for (int i = 0; i < count; i++) {
                int base = PackFormat.HEADER_SIZE + i * PackFormat.ENTRY_SIZE;
                String snapshot  = readStr(full, base + PackFormat.ENTRY_SNAPSHOT, 64);
                String namespace = readStr(full, base + PackFormat.ENTRY_NAMESPACE, 32);
                String table     = readStr(full, base + PackFormat.ENTRY_TABLE, 32);
                String col       = readStr(full, base + PackFormat.ENTRY_COLUMN, 32);
                int fragId       = full.getInt(base + PackFormat.ENTRY_FRAGMENT_ID);
                long dataOffset  = full.getLong(base + PackFormat.ENTRY_DATA_OFFSET);
                long dataSize    = full.getLong(base + PackFormat.ENTRY_DATA_SIZE);

                ssg.mdb.api.FragmentId id = new ssg.mdb.api.FragmentId(snapshot, namespace, table, col, fragId);
                register(id.toPath(), packFile, dataSectionStart + dataOffset, dataSize);
            }
        }
    }

    private static String readStr(java.nio.ByteBuffer buf, int pos, int len) {
        byte[] bytes = new byte[len];
        for (int i = 0; i < len; i++) {
            byte b = buf.get(pos + i);
            if (b == 0) return new String(bytes, 0, i, java.nio.charset.StandardCharsets.UTF_8);
            bytes[i] = b;
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }
}
