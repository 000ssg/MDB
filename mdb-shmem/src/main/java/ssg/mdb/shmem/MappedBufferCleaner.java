package ssg.mdb.shmem;

import java.io.File;
import java.nio.MappedByteBuffer;
import java.nio.file.Path;

/**
 * Utility to clean up a {@link MappedByteBuffer} and its backing file.
 *
 * <p>On Windows, {@code FileChannel.map()} creates a native file mapping
 * that holds a file handle until the JVM exits, even after the channel is
 * closed and the buffer is unmapped via reflection.
 *
 * <p>This utility aggressively releases the mapping and ensures the file
 * can be deleted before {@code @TempDir} cleanup runs.
 *
 * @since 0.1.0
 */
public final class MappedBufferCleaner {

    private MappedBufferCleaner() {}

    /**
     * Attempts to unmap a mapped buffer and release its native file handle.
     * Works on Unix where unmap is synchronous; on Windows it makes the
     * buffer eligible for GC collection.
     */
    public static void unmap(MappedByteBuffer buffer) {
        if (buffer == null) return;
        try {
            // sun.misc.Cleaner / jdk.internal.ref.Cleaner via reflection.
            // Requires --add-opens java.base/java.nio=ALL-UNNAMED on Java 17+.
            // Fall through silently if reflection is blocked.
            java.lang.reflect.Method cleanerMethod = Class.forName("java.nio.DirectByteBuffer").getMethod("cleaner");
            cleanerMethod.setAccessible(true);
            Object cleaner = cleanerMethod.invoke(buffer);
            if (cleaner != null) {
                try {
                    Class.forName("sun.misc.Cleaner").getMethod("clean").invoke(cleaner);
                } catch (ClassNotFoundException ex) {
                    Class.forName("jdk.internal.ref.Cleaner").getMethod("clean").invoke(cleaner);
                }
            }
        } catch (Exception ignored) {
            // reflection may be blocked; GC fallback below handles this case
        }
    }

    /**
     * Delete a file that may still be referenced by a {@link MappedByteBuffer}.
     * Forces GC to release the native handle and retries deletion.
     * Falls back to {@link File#deleteOnExit()} if deletion still fails.
     *
     * @param path the file to delete
     */
    public static void deleteMappedFile(Path path) {
        if (path == null) return;
        File file = path.toFile();

        for (int attempt = 0; attempt <= 3; attempt++) {
            if (attempt > 0) {
                System.gc();
                try { Thread.sleep(100 * attempt); } catch (InterruptedException ignored) {}
            }
            if (file.delete()) return;
        }

        // Last resort: defer to JVM shutdown
        file.deleteOnExit();
    }
}
