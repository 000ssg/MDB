package ssg.mdb.cache;

import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/** Reads a {@code .pack} file, providing access by path or by {@link FragmentId}. */
public final class PackFileReader {

    private final Path packFilePath;

    public PackFileReader(Path packFilePath) {
        this.packFilePath = packFilePath;
    }

    /**
     * Loads all fragments from the pack file.
     * @return map of fragment path → fragment
     */
    public Map<String, Fragment> loadAll() throws IOException {
        try (FileChannel ch = FileChannel.open(packFilePath, StandardOpenOption.READ)) {
            ByteBuffer header = readHeader(ch);
            int count = header.getInt(12);
            long dataSectionStart = (long) PackFormat.HEADER_SIZE + (long) count * PackFormat.ENTRY_SIZE;

            Map<String, Fragment> result = new HashMap<>();
            for (int i = 0; i < count; i++) {
                EntryInfo e = readEntry(header, i);
                byte[] data = readData(ch, dataSectionStart + e.dataOffset, (int) e.dataSize);
                Fragment f = Fragment.uncompressed(e.id, data);
                result.put(e.id.toPath(), f);
            }
            return result;
        }
    }

    /**
     * Loads a single fragment by id.
     * @return the fragment, or null if not found in this pack
     */
    public Fragment load(FragmentId id) throws IOException {
        try (FileChannel ch = FileChannel.open(packFilePath, StandardOpenOption.READ)) {
            ByteBuffer header = readHeader(ch);
            int count = header.getInt(12);
            long dataSectionStart = (long) PackFormat.HEADER_SIZE + (long) count * PackFormat.ENTRY_SIZE;

            for (int i = 0; i < count; i++) {
                EntryInfo e = readEntry(header, i);
                if (e.id.equals(id)) {
                    byte[] data = readData(ch, dataSectionStart + e.dataOffset, (int) e.dataSize);
                    return Fragment.uncompressed(id, data);
                }
            }
            return null;
        }
    }

    // ── internals ──────────────────────────────────────────────────────────────

    private ByteBuffer readHeader(FileChannel ch) throws IOException {
        long indexSize = PackFormat.HEADER_SIZE;
        // First read just the header to get count
        ByteBuffer hdr = ByteBuffer.allocate(PackFormat.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        ch.read(hdr, 0);
        hdr.flip();
        long magic = hdr.getLong(0);
        if (magic != PackFormat.MAGIC) throw new IOException("Invalid pack file magic: " + packFilePath);
        int count = hdr.getInt(12);

        // Now read header + full index
        int fullSize = PackFormat.HEADER_SIZE + count * PackFormat.ENTRY_SIZE;
        ByteBuffer full = ByteBuffer.allocate(fullSize).order(ByteOrder.LITTLE_ENDIAN);
        ch.read(full, 0);
        full.flip();
        return full;
    }

    private EntryInfo readEntry(ByteBuffer buf, int index) {
        int base = PackFormat.HEADER_SIZE + index * PackFormat.ENTRY_SIZE;
        String snapshot  = readFixedString(buf, base + PackFormat.ENTRY_SNAPSHOT, 64);
        String namespace = readFixedString(buf, base + PackFormat.ENTRY_NAMESPACE, 32);
        String table     = readFixedString(buf, base + PackFormat.ENTRY_TABLE, 32);
        String column    = readFixedString(buf, base + PackFormat.ENTRY_COLUMN, 32);
        long fragId      = buf.getLong(base + PackFormat.ENTRY_FRAGMENT_ID);
        long dataOffset  = buf.getLong(base + PackFormat.ENTRY_DATA_OFFSET);
        long dataSize    = buf.getLong(base + PackFormat.ENTRY_DATA_SIZE);
        boolean compressed = buf.get(base + PackFormat.ENTRY_COMPRESSED) != 0;

        return new EntryInfo(new FragmentId(snapshot, namespace, table, column, fragId),
                dataOffset, dataSize, compressed);
    }

    private byte[] readData(FileChannel ch, long absoluteOffset, int size) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(size);
        int read = 0;
        while (read < size) {
            int n = ch.read(buf, absoluteOffset + read);
            if (n < 0) throw new java.io.EOFException("Unexpected EOF in pack file");
            read += n;
        }
        return buf.array();
    }

    private static String readFixedString(ByteBuffer buf, int pos, int fieldLen) {
        byte[] bytes = new byte[fieldLen];
        for (int i = 0; i < fieldLen; i++) {
            byte b = buf.get(pos + i);
            if (b == 0) return new String(bytes, 0, i, StandardCharsets.UTF_8);
            bytes[i] = b;
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private record EntryInfo(FragmentId id, long dataOffset, long dataSize, boolean compressed) {}
}
