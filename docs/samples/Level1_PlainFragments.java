import ssg.mdb.api.*;
import ssg.mdb.ipc.*;
import ssg.mdb.server.*;
import ssg.mdb.shmem.ShmemLayout;

import java.nio.file.*;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Level 1 — Plain (untyped) fragments.
 *
 * Demonstrates:
 *  - Starting JavaMdbServer in-process
 *  - Saving and loading a plain byte-array fragment via shmem
 *  - Saving and loading via TCP
 *  - Deleting a fragment and checking exists()
 *
 * Compile and run:
 *   javac -cp $CP docs/samples/Level1_PlainFragments.java -d /tmp/mdb_samples
 *   java  -cp $CP:/tmp/mdb_samples Level1_PlainFragments
 */
public class Level1_PlainFragments {

    public static void main(String[] args) throws Exception {
        Path tmpDir = Files.createTempDirectory("mdb_level1_");
        String shmemPath = tmpDir.resolve("shmem").toString();
        String basePath  = tmpDir.resolve("data").toString();
        Files.createDirectories(Path.of(basePath));

        // ── Start the Java server in-process ─────────────────────────────────
        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath)
            .basePath(basePath)
            .commandSlots(16)
            .arenaSize(16L * 1024 * 1024)   // 16 MB arena
            .rowsPerFragment(65535)
            .compressionMode(CompressionMode.SERVER_SIDE)
            .tcpPort(0)                       // 0 = ephemeral port
            .build();
        server.start();

        // Wait for the server to create the shmem file
        long deadline = System.currentTimeMillis() + 5_000;
        while (!Files.exists(Path.of(shmemPath)) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        System.out.println("Server started. shmem: " + shmemPath);

        // ── Connect a shmem client ────────────────────────────────────────────
        long shmemSize = ShmemLayout.HEADER_SIZE
            + 16L * ShmemLayout.SLOT_SIZE
            + 16L * 1024 * 1024;
        ShmemChannel channel = new ShmemChannel(shmemPath, shmemSize);
        MdbConfig cfg = MdbConfig.defaults(basePath).withCommandSlots(16);
        ShmemFragmentStore shmemStore = new ShmemFragmentStore(channel, cfg);

        // ── Save a plain fragment via shmem ───────────────────────────────────
        FragmentId id = new FragmentId("_live", "demo", "contacts", "name", 1L);
        byte[] value = "Alice".getBytes(UTF_8);
        shmemStore.save(Fragment.uncompressed(id, value));
        System.out.println("Saved fragment: " + id);

        // ── Load it back ──────────────────────────────────────────────────────
        Fragment loaded = shmemStore.load(id);
        assert loaded != null;
        System.out.println("Loaded via shmem: " + new String(loaded.data(), UTF_8)); // Alice

        // ── Check exists() ────────────────────────────────────────────────────
        System.out.println("exists: " + shmemStore.exists(id)); // true

        // ── Save a second fragment ────────────────────────────────────────────
        FragmentId id2 = new FragmentId("_live", "demo", "contacts", "name", 2L);
        shmemStore.save(Fragment.uncompressed(id2, "Bob".getBytes(UTF_8)));

        // ── Delete the first fragment ─────────────────────────────────────────
        shmemStore.delete(id);
        System.out.println("After delete, exists: " + shmemStore.exists(id)); // false
        System.out.println("id2 still exists: " + shmemStore.exists(id2));    // true

        // ── Load via TCP ──────────────────────────────────────────────────────
        int tcpPort = server.boundTcpPort();
        System.out.println("TCP port: " + tcpPort);
        try (TcpFragmentStore tcpStore = new TcpFragmentStore("127.0.0.1", tcpPort, 2,
                MdbConfig.defaults(basePath))) {
            tcpStore.save(Fragment.uncompressed(id2, "Bob-via-tcp".getBytes(UTF_8)));
            Fragment tcpLoaded = tcpStore.load(id2);
            assert tcpLoaded != null;
            System.out.println("Loaded via TCP: " + new String(tcpLoaded.data(), UTF_8));
        }

        // ── Cleanup ───────────────────────────────────────────────────────────
        shmemStore.close();
        channel.close();
        server.close();
        System.out.println("Done.");
    }
}
