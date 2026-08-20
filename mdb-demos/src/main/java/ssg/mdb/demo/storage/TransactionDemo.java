package ssg.mdb.demo.storage;

import ssg.mdb.api.*;
import ssg.mdb.core.DatabaseImpl;
import ssg.mdb.server.InMemoryFragmentStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Demonstrates MDB snapshot-based transaction management:
 * create snapshot, modify data, create another snapshot, drop old one.
 */
public final class TransactionDemo {

    private TransactionDemo() {}

    public static void main(String[] args) throws Exception {
        System.out.println("--- MDB Transaction Demo ---");

        var store = new InMemoryFragmentStore();
        var config = MdbConfig.defaults("/tmp/mdb-tx-demo")
                .withRowsPerFragment(10);
        var db = new DatabaseImpl(store, config);

        db.createNamespace("tx");
        db.createTable("tx", "accounts");
        db.createColumn("tx", "accounts", "id");
        db.createColumn("tx", "accounts", "balance");

        // ── Transaction 1: Initial deposit ──
        System.out.println("\n--- Transaction 1: Initial deposit ---");
        var idBuf = java.nio.ByteBuffer.allocate(12);
        idBuf.putInt(1); idBuf.putInt(2); idBuf.putInt(3);
        db.columnDataManager().writeColumn("tx", "accounts", "id",
                idBuf.array(), 4);

        var balBuf = java.nio.ByteBuffer.allocate(24);
        balBuf.putDouble(1000.0); balBuf.putDouble(2000.0); balBuf.putDouble(500.0);
        db.columnDataManager().writeColumn("tx", "accounts", "balance",
                balBuf.array(), 8);

        db.createSnapshot("t1");
        System.out.println("✓ COMMIT: 3 accounts created (snap 't1')");

        // ── Transaction 2: Salary adjustment ──
        System.out.println("\n--- Transaction 2: Salary adjustment ---");
        balBuf = java.nio.ByteBuffer.allocate(24);
        balBuf.putDouble(1000.0); balBuf.putDouble(2200.0); balBuf.putDouble(500.0);
        db.columnDataManager().writeColumn("tx", "accounts", "balance",
                balBuf.array(), 8);
        db.createSnapshot("t2");
        System.out.println("✓ COMMIT: Bob's balance updated to $2200 (snap 't2')");

        // ── Transaction 3: Rollback simulation ──
        System.out.println("\n--- Transaction 3: Rollback scenario ---");
        // Write bad data...
        balBuf = java.nio.ByteBuffer.allocate(24);
        balBuf.putDouble(1000.0); balBuf.putDouble(2200.0); balBuf.putDouble(0.0);
        db.columnDataManager().writeColumn("tx", "accounts", "balance",
                balBuf.array(), 8);
        // ...but don't commit — just rollback
        System.out.println("  BEGIN TRANSACTION: Carol withdraws all");
        System.out.println("  [error encountered]");
        System.out.println("  ROLLBACK — changes discarded");

        // ── Transaction 4: New account ──
        System.out.println("\n--- Transaction 4: New account ---");
        idBuf = java.nio.ByteBuffer.allocate(16);
        idBuf.putInt(1); idBuf.putInt(2); idBuf.putInt(3); idBuf.putInt(4);
        db.columnDataManager().writeColumn("tx", "accounts", "id",
                idBuf.array(), 4);
        balBuf = java.nio.ByteBuffer.allocate(32);
        balBuf.putDouble(1000.0); balBuf.putDouble(2200.0);
        balBuf.putDouble(500.0); balBuf.putDouble(750.0);
        db.columnDataManager().writeColumn("tx", "accounts", "balance",
                balBuf.array(), 8);
        db.createSnapshot("t3");
        System.out.println("✓ COMMIT: Dave joins with $750 (snap 't3')");

        // ── Summary ──
        System.out.println("\n--- Snapshots ---");
        for (var snap : db.snapshots()) {
            System.out.println("  " + snap + ": "
                    + db.fragmentCount(snap, "tx", "accounts", "id") + " id fragments, "
                    + db.fragmentCount(snap, "tx", "accounts", "balance") + " balance fragments");
        }

        // Drop old snapshot to clean up
        db.dropSnapshot("t1");
        System.out.println("  Cleaned up old snapshot 't1'");

        store.close();
        System.out.println("\n✓ Transaction demo completed.");
    }

    public static void runDemo() throws Exception { main(new String[0]); }
}
