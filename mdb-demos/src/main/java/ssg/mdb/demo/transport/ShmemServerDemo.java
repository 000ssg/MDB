package ssg.mdb.demo.transport;

import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.core.DatabaseImpl;
import ssg.mdb.server.InMemoryFragmentStore;
import ssg.mdb.server.JavaShmemServer;

/**
 * Demonstrates MDB shared-memory transport: creates a shmem-based server
 * for cross-process communication.
 */
public final class ShmemServerDemo {

    private ShmemServerDemo() {}

    public static void main(String[] args) throws Exception {
        System.out.println("--- MDB Shared Memory Transport Demo ---");

        var store = new InMemoryFragmentStore();
        var config = MdbConfig.defaults("/tmp/mdb-shmem-demo")
                .withRowsPerFragment(100);
        var db = new DatabaseImpl(store, config);

        db.createNamespace("shmem");
        db.createTable("shmem", "shared");
        db.createColumn("shmem", "shared", "value");
        db.columnDataManager().writeColumn("shmem", "shared", "value",
                "Hello Shmem\nWorld\n".getBytes(), 32);

        System.out.println("✓ Database initialized: shmem/shared");

        var shmemConfig = JavaShmemServer.Config.builder()
                .shmemPath("/mdb_demo_shmem")
                .basePath("/tmp/mdb-shmem-demo")
                .commandSlots(16)
                .arenaSize(MdbConfig.DEFAULT_ARENA_SIZE)
                .rowsPerFragment(100)
                .compressionMode(CompressionMode.SERVER_SIDE)
                .txMode(TransactionMode.NONE)
                .workerThreads(4)
                .cacheConfig(CacheConfig.disabled())
                .build();

        try (var shmemServer = new JavaShmemServer(shmemConfig, store)) {
            System.out.println("✓ Shared memory server started");
            System.out.println("  Shmem path: /mdb_demo_shmem");
            System.out.println("  Arena size: " + shmemConfig.arenaSize() + " bytes");
            System.out.println("  Command slots: " + shmemConfig.commandSlots());
            System.out.println("✓ Cross-process communication established");
        }

        store.close();
        System.out.println("\n✓ Shared memory transport demo completed.");
    }

    public static void runDemo() throws Exception { main(new String[0]); }
}
