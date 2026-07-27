import ssg.mdb.api.*;
import ssg.mdb.ipc.*;
import ssg.mdb.server.*;
import ssg.mdb.shmem.ShmemLayout;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.List;

/**
 * Level 2 — Structured fragments.
 *
 * Demonstrates:
 *  - Creating a StructuredFragmentMeta with min/max values, row count, row flags
 *  - Saving a structured fragment (.sfrag)
 *  - Searching with FragmentSearchOp.CONTAINING and IN_RANGE
 *  - Interpreting search results (which fragment IDs match a value range)
 *
 * Compile and run:
 *   javac -cp $CP docs/samples/Level2_StructuredFragments.java -d /tmp/mdb_samples
 *   java  -cp $CP:/tmp/mdb_samples Level2_StructuredFragments
 */
public class Level2_StructuredFragments {

    public static void main(String[] args) throws Exception {
        Path tmpDir = Files.createTempDirectory("mdb_level2_");
        String shmemPath = tmpDir.resolve("shmem").toString();
        String basePath  = tmpDir.resolve("data").toString();
        Files.createDirectories(Path.of(basePath));

        // Start server (structured fragments require the Java server)
        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath)
            .basePath(basePath)
            .commandSlots(16)
            .arenaSize(16L * 1024 * 1024)
            .build();
        server.start();

        long deadline = System.currentTimeMillis() + 5_000;
        while (!Files.exists(Path.of(shmemPath)) && System.currentTimeMillis() < deadline) Thread.sleep(10);

        long shmemSize = ShmemLayout.HEADER_SIZE + 16L * ShmemLayout.SLOT_SIZE + 16L * 1024 * 1024;
        ShmemChannel channel = new ShmemChannel(shmemPath, shmemSize);
        MdbConfig cfg = MdbConfig.defaults(basePath).withCommandSlots(16);
        ShmemFragmentStore store = new ShmemFragmentStore(channel, cfg);

        // ── Build a fragment containing 500 long values in the range [100, 599] ─
        // The data layout is: for each row: 1-byte flag (2=PRESENT) + 8-byte XOR-encoded long
        int rowCount = 500;
        byte[] data = new byte[rowCount * 9];
        for (int i = 0; i < rowCount; i++) {
            long value = 100L + i; // values 100..599
            data[i * 9] = 2; // PRESENT_HAS_VALUE
            long enc = value ^ Long.MIN_VALUE;
            for (int b = 0; b < 8; b++) data[i * 9 + 1 + b] = (byte)(enc >>> (56 - b * 8));
        }

        // ── Build metadata: min=100, max=599, rowCount=500 ───────────────────
        byte[] minBytes = encodeLong(100L);
        byte[] maxBytes = encodeLong(599L);
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            minBytes, maxBytes,
            rowCount, rowCount, // rowCount, nonNullCount
            0, rowCount - 1,    // minRowIndex, maxRowIndex
            0,                  // nullRowFlags (none null)
            StructuredFragmentMeta.FragmentState.NEW,
            System.currentTimeMillis(),
            null);              // sortOrder

        // ── Save the structured fragment ──────────────────────────────────────
        FragmentId id1 = new FragmentId("_live", "demo", "orders", "amount", 1L);
        store.save(Fragment.structured(id1, data, meta));
        System.out.println("Saved structured fragment: " + id1);

        // ── Save a second fragment with range [1000, 1499] ───────────────────
        byte[] data2 = new byte[rowCount * 9];
        for (int i = 0; i < rowCount; i++) {
            long value = 1000L + i;
            data2[i * 9] = 2;
            long enc = value ^ Long.MIN_VALUE;
            for (int b = 0; b < 8; b++) data2[i * 9 + 1 + b] = (byte)(enc >>> (56 - b * 8));
        }
        StructuredFragmentMeta meta2 = new StructuredFragmentMeta(
            encodeLong(1000L), encodeLong(1499L),
            rowCount, rowCount, 0, rowCount - 1, 0,
            StructuredFragmentMeta.FragmentState.NEW, System.currentTimeMillis(), null);

        FragmentId id2 = new FragmentId("_live", "demo", "orders", "amount", 2L);
        store.save(Fragment.structured(id2, data2, meta2));
        System.out.println("Saved structured fragment: " + id2);

        // ── Search: which fragments CONTAIN the value 300? ───────────────────
        FragmentSearchRequest containsReq = new FragmentSearchRequest(
            "_live", "demo", "orders",
            List.of("amount"),
            FragmentSearchOp.CONTAINING,
            encodeLong(300L), null);
        List<Long> containsResult = store.searchFragments(containsReq);
        System.out.println("Fragments containing 300: " + containsResult); // [1]

        // ── Search: which fragments overlap the range [500, 1200]? ───────────
        FragmentSearchRequest rangeReq = new FragmentSearchRequest(
            "_live", "demo", "orders",
            List.of("amount"),
            FragmentSearchOp.IN_RANGE,
            encodeLong(500L), encodeLong(1200L));
        List<Long> rangeResult = store.searchFragments(rangeReq);
        System.out.println("Fragments with range [500, 1200]: " + rangeResult); // [1, 2]

        // ── Cleanup ───────────────────────────────────────────────────────────
        store.close();
        channel.close();
        server.close();
        System.out.println("Done.");
    }

    /** Encode a long into the XOR-offset comparable binary format used by MDB. */
    private static byte[] encodeLong(long value) {
        long enc = value ^ Long.MIN_VALUE;
        byte[] bytes = new byte[8];
        for (int i = 0; i < 8; i++) bytes[i] = (byte)(enc >>> (56 - i * 8));
        return bytes;
    }
}
