package ssg.mdb.ipc;

import ssg.mdb.api.MdbException;
import ssg.mdb.shmem.MappedBufferCleaner;
import ssg.mdb.shmem.ShmemLayout;

import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Maps a file-backed shared memory region created by the C++ mdb-server.
 *
 * <p>The C++ server creates a plain file at {@code shmemPath} and truncates it to
 * the required size. Java maps the same file with {@link FileChannel#map}. This
 * avoids POSIX {@code shm_open} kernel objects, which are not visible as filesystem
 * files on macOS and therefore cannot be opened via {@link java.io.RandomAccessFile}.
 *
 * <p>{@code shmemPath} is the full filesystem path passed to the server's {@code --shmem}
 * argument (e.g. {@code /tmp/mdb_shmem}).
 */
public class ShmemChannel implements AutoCloseable {

    private final MappedByteBuffer buffer;
    private final RandomAccessFile raf;

    /**
     * @param shmemPath  full file path of the shared memory backing file
     * @param expectedSize  total byte size of the mapped region
     */
    public ShmemChannel(String shmemPath, long expectedSize) throws MdbException {
        try {
            raf = new RandomAccessFile(shmemPath, "rw");
            buffer = raf.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, expectedSize);
            buffer.order(ByteOrder.LITTLE_ENDIAN);
            validateMagic();
        } catch (Exception e) {
            throw new MdbException("Failed to open shared memory file: " + shmemPath, e);
        }
    }

    private void validateMagic() throws MdbException {
        long magic = buffer.getLong(ShmemLayout.HEADER_MAGIC);
        if (magic != ShmemLayout.MAGIC) {
            throw new MdbException(String.format(
                    "Invalid shmem magic: 0x%X (expected 0x%X)", magic, ShmemLayout.MAGIC));
        }
    }

    public MappedByteBuffer buffer() { return buffer; }

    @Override
    public void close() throws Exception {
        MappedBufferCleaner.unmap(buffer);
        raf.close();
    }
}
