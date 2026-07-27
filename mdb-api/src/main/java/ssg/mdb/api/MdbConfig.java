package ssg.mdb.api;

/**
 * Immutable configuration for an MDB instance.
 *
 * @param rowsPerFragment   max rows in one fragment (default 65535)
 * @param compressionMode   who compresses/decompresses
 * @param algorithm         compression algorithm to use
 * @param integrationMode   JNI or shared-memory IPC
 * @param shmemName         POSIX shared memory segment name (e.g. "/mdb_shmem")
 * @param arenaSize         size of data arena in shared memory (bytes)
 * @param commandSlots      number of concurrent command slots
 * @param baseDirectory     root directory for fragment files
 * @param transactionMode   which side manages transactions (default NONE)
 */
public record MdbConfig(
        int rowsPerFragment,
        CompressionMode compressionMode,
        CompressionAlgorithm algorithm,
        IntegrationMode integrationMode,
        String shmemName,
        long arenaSize,
        int commandSlots,
        String baseDirectory,
        TransactionMode transactionMode
) {
    public static final int DEFAULT_ROWS_PER_FRAGMENT = 65535;
    public static final long DEFAULT_ARENA_SIZE = 256L * 1024 * 1024;
    public static final int DEFAULT_COMMAND_SLOTS = 16;

    /**
     * Recommended slot count for high-concurrency deployments (e.g. 8+ concurrent writers).
     * Using 128 slots eliminates the ring-buffer bottleneck observed at the default 16–32 slots
     * under 4 concurrent writers, trading slightly more shmem file space (128 × 512 B = 64 KB extra).
     */
    public static final int RECOMMENDED_CONCURRENT_SLOTS = 128;

    public MdbConfig {
        if (rowsPerFragment <= 0) throw new IllegalArgumentException("rowsPerFragment must be > 0");
        if (shmemName == null || shmemName.isBlank()) throw new IllegalArgumentException("shmemName must not be blank");
        if (arenaSize <= 0) throw new IllegalArgumentException("arenaSize must be > 0");
        if (commandSlots <= 0) throw new IllegalArgumentException("commandSlots must be > 0");
        if (baseDirectory == null || baseDirectory.isBlank()) throw new IllegalArgumentException("baseDirectory must not be blank");
        if (transactionMode == null) transactionMode = TransactionMode.NONE;
    }

    public static MdbConfig defaults(String baseDirectory) {
        return new MdbConfig(
                DEFAULT_ROWS_PER_FRAGMENT,
                CompressionMode.SERVER_SIDE,
                CompressionAlgorithm.LZ4,
                IntegrationMode.JNI,
                "/mdb_shmem",
                DEFAULT_ARENA_SIZE,
                DEFAULT_COMMAND_SLOTS,
                baseDirectory,
                TransactionMode.NONE
        );
    }

    public MdbConfig withCompressionMode(CompressionMode mode) {
        return new MdbConfig(rowsPerFragment, mode, algorithm, integrationMode, shmemName, arenaSize, commandSlots, baseDirectory, transactionMode);
    }

    public MdbConfig withIntegrationMode(IntegrationMode mode) {
        return new MdbConfig(rowsPerFragment, compressionMode, algorithm, mode, shmemName, arenaSize, commandSlots, baseDirectory, transactionMode);
    }

    public MdbConfig withRowsPerFragment(int rows) {
        return new MdbConfig(rows, compressionMode, algorithm, integrationMode, shmemName, arenaSize, commandSlots, baseDirectory, transactionMode);
    }

    public MdbConfig withTransactionMode(TransactionMode mode) {
        return new MdbConfig(rowsPerFragment, compressionMode, algorithm, integrationMode, shmemName, arenaSize, commandSlots, baseDirectory, mode);
    }

    public MdbConfig withCommandSlots(int slots) {
        return new MdbConfig(rowsPerFragment, compressionMode, algorithm, integrationMode, shmemName, arenaSize, slots, baseDirectory, transactionMode);
    }
}
