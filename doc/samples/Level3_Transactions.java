import ssg.mdb.api.*;
import ssg.mdb.ipc.*;
import ssg.mdb.server.*;
import ssg.mdb.shmem.ShmemLayout;
import ssg.mdb.tx.*;

import java.nio.file.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Level 3 — Transactions (optimistic concurrency).
 *
 * Demonstrates:
 *  - Begin transaction, write 3 fragments under the tx snapshot
 *  - Commit: fragments become visible in _live
 *  - Two concurrent transactions targeting the same fragment: the second commit
 *    gets a ConflictException
 *  - Rollback: the tx snapshot is discarded
 *
 * Compile and run:
 *   javac -cp $CP docs/samples/Level3_Transactions.java -d /tmp/mdb_samples
 *   java  -cp $CP:/tmp/mdb_samples Level3_Transactions
 */
public class Level3_Transactions {

    public static void main(String[] args) throws Exception {
        Path tmpDir = Files.createTempDirectory("mdb_level3_");
        String shmemPath = tmpDir.resolve("shmem").toString();
        String basePath  = tmpDir.resolve("data").toString();
        Files.createDirectories(Path.of(basePath));

        // Server must be started with SERVER_SIDE transaction mode
        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath)
            .basePath(basePath)
            .commandSlots(16)
            .arenaSize(16L * 1024 * 1024)
            .txMode(TransactionMode.SERVER_SIDE)
            .build();
        server.start();

        long deadline = System.currentTimeMillis() + 5_000;
        while (!Files.exists(Path.of(shmemPath)) && System.currentTimeMillis() < deadline) Thread.sleep(10);

        long shmemSize = ShmemLayout.HEADER_SIZE + 16L * ShmemLayout.SLOT_SIZE + 16L * 1024 * 1024;
        ShmemChannel channel = new ShmemChannel(shmemPath, shmemSize);
        MdbConfig cfg = MdbConfig.defaults(basePath)
            .withCommandSlots(16)
            .withTransactionMode(TransactionMode.SERVER_SIDE);
        ShmemFragmentStore store = new ShmemFragmentStore(channel, cfg);
        ShmemServerTransactionManager txm = new ShmemServerTransactionManager(store, cfg);

        // ── Demo 1: Basic commit ──────────────────────────────────────────────
        System.out.println("--- Demo 1: basic commit ---");
        TransactionHandle tx = txm.begin();
        System.out.println("Transaction snapshot: " + tx.snapshot());

        // Write 3 fragments into the transaction snapshot
        String snap = tx.snapshot();
        for (int i = 1; i <= 3; i++) {
            FragmentId fid = new FragmentId(snap, "demo", "items", "name", i);
            store.save(Fragment.uncompressed(fid, ("item-" + i).getBytes(UTF_8)));
        }

        tx.commit();
        System.out.println("Committed. Fragments now visible in _live.");

        // Verify: load from _live
        for (int i = 1; i <= 3; i++) {
            FragmentId fid = new FragmentId("_live", "demo", "items", "name", i);
            Fragment f = store.load(fid);
            System.out.println("  _live item " + i + ": " + (f == null ? "null" : new String(f.data(), UTF_8)));
        }

        // ── Demo 2: Conflict detection ────────────────────────────────────────
        System.out.println("\n--- Demo 2: conflict detection ---");
        TransactionHandle txA = txm.begin();
        TransactionHandle txB = txm.begin();

        // Both transactions write to the same fragment
        FragmentId shared = new FragmentId(txA.snapshot(), "demo", "items", "name", 1L);
        store.save(Fragment.uncompressed(shared, "update-from-A".getBytes(UTF_8)));

        FragmentId sharedB = new FragmentId(txB.snapshot(), "demo", "items", "name", 1L);
        store.save(Fragment.uncompressed(sharedB, "update-from-B".getBytes(UTF_8)));

        // txA commits first — succeeds
        txA.commit();
        System.out.println("txA committed successfully.");

        // txB attempts to commit — detects conflict with txA
        try {
            txB.commit();
            System.out.println("txB committed (unexpected).");
        } catch (ConflictException e) {
            System.out.println("txB got ConflictException (expected): " + e.getMessage());
            txB.rollback(); // clean up the orphaned snapshot
            System.out.println("txB rolled back.");
        }

        // ── Demo 3: Rollback ──────────────────────────────────────────────────
        System.out.println("\n--- Demo 3: rollback ---");
        TransactionHandle txC = txm.begin();
        FragmentId tempId = new FragmentId(txC.snapshot(), "demo", "items", "name", 99L);
        store.save(Fragment.uncompressed(tempId, "temporary".getBytes(UTF_8)));

        txC.rollback();
        System.out.println("Rolled back txC.");

        // The fragment should not appear in _live
        Fragment afterRollback = store.load(new FragmentId("_live", "demo", "items", "name", 99L));
        System.out.println("Fragment 99 in _live after rollback: " + afterRollback); // null

        // ── Cleanup ───────────────────────────────────────────────────────────
        store.close();
        channel.close();
        server.close();
        System.out.println("\nDone.");
    }
}
