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
import java.util.List;

/**
 * Writes a list of {@link Fragment} objects to a {@code .pack} file.
 *
 * <p>Format:
 * <ol>
 *   <li>Header: magic(8) + version(4) + count(4) = 16 bytes
 *   <li>Index section: count × 196-byte entries
 *   <li>Data section: fragment bytes concatenated
 * </ol>
 */
public final class PackFileWriter {

    private PackFileWriter() {}

    /**
     * Writes fragments to packFilePath.
     * @return the number of bytes written
     */
    public static long write(Path packFilePath, List<Fragment> fragments) throws IOException {
        int count = fragments.size();
        long dataSectionStart = (long) PackFormat.HEADER_SIZE + (long) count * PackFormat.ENTRY_SIZE;

        // Compute total file size
        long dataSize = 0;
        for (Fragment f : fragments) dataSize += f.data().length;
        long totalSize = dataSectionStart + dataSize;

        // Build header + index
        ByteBuffer header = ByteBuffer.allocate((int) dataSectionStart).order(ByteOrder.LITTLE_ENDIAN);
        header.putLong(PackFormat.MAGIC);
        header.putInt(PackFormat.VERSION);
        header.putInt(count);

        // Compute data offsets for each fragment
        long[] offsets = new long[count];
        long cursor = 0;
        for (int i = 0; i < count; i++) {
            offsets[i] = cursor;
            cursor += fragments.get(i).data().length;
        }

        // Write index entries
        for (int i = 0; i < count; i++) {
            Fragment f = fragments.get(i);
            FragmentId id = f.id();
            int entryStart = PackFormat.HEADER_SIZE + i * PackFormat.ENTRY_SIZE;

            writeFixedString(header, entryStart + PackFormat.ENTRY_SNAPSHOT, id.snapshot(), 64);
            writeFixedString(header, entryStart + PackFormat.ENTRY_NAMESPACE, id.namespace(), 32);
            writeFixedString(header, entryStart + PackFormat.ENTRY_TABLE, id.table(), 32);
            writeFixedString(header, entryStart + PackFormat.ENTRY_COLUMN, id.column(), 32);
            header.putLong(entryStart + PackFormat.ENTRY_FRAGMENT_ID, id.fragmentId());
            header.putLong(entryStart + PackFormat.ENTRY_DATA_OFFSET, offsets[i]);
            header.putLong(entryStart + PackFormat.ENTRY_DATA_SIZE, f.data().length);
            header.putLong(entryStart + PackFormat.ENTRY_ORIG_SIZE, f.data().length);
            header.putInt(entryStart + PackFormat.ENTRY_ALGORITHM, 0);
            header.put(entryStart + PackFormat.ENTRY_COMPRESSED, (byte) 0);
        }

        // Position is still at 16 (after sequential puts); reset to 0 and set limit to full size
        header.position(0);
        header.limit((int) dataSectionStart);

        try (FileChannel ch = FileChannel.open(packFilePath,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            while (header.hasRemaining()) ch.write(header);
            for (Fragment f : fragments) {
                ByteBuffer data = ByteBuffer.wrap(f.data());
                while (data.hasRemaining()) ch.write(data);
            }
        }

        return totalSize;
    }

    private static void writeFixedString(ByteBuffer buf, int pos, String s, int fieldLen) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        int len = Math.min(bytes.length, fieldLen - 1);
        for (int i = 0; i < fieldLen; i++) {
            buf.put(pos + i, i < len ? bytes[i] : 0);
        }
    }
}
