package ssg.mdb.demo.server;

import ssg.mdb.api.*;
import ssg.mdb.core.DatabaseImpl;
import ssg.mdb.server.InMemoryFragmentStore;

/**
 * Demonstrates basic MDB in-memory operations: create schema, insert rows,
 * read column data, and snapshot management.
 */
public final class SimpleServerDemo {

    private SimpleServerDemo() {}

    public static void main(String[] args) throws Exception {
        System.out.println("--- MDB Simple Server Demo ---");

        var store = new InMemoryFragmentStore();
        var config = MdbConfig.defaults("/tmp/mdb-demo")
                .withRowsPerFragment(10);
        var db = new DatabaseImpl(store, config);

        // ── Schema creation ──
        db.createNamespace("demo");
        db.createTable("demo", "users");
        db.createColumn("demo", "users", "id");
        db.createColumn("demo", "users", "name");
        db.createColumn("demo", "users", "active");

        // ── Insert rows (column-store: write each column independently) ──
        int[] ids = {1, 2, 3};
        java.nio.ByteBuffer idBuf = java.nio.ByteBuffer.allocate(ids.length * 4);
        for (int id : ids) idBuf.putInt(id);
        db.columnDataManager().writeColumn("demo", "users", "id", idBuf.array(), 4);
        System.out.println("✓ Inserted 3 user IDs");

        String[] names = {"Alice", "Bob", "Carol"};
        java.nio.ByteBuffer nameBuf = java.nio.ByteBuffer.allocate(names.length * 16);
        for (String name : names) {
            byte[] bytes = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            nameBuf.put(bytes);
            for (int i = bytes.length; i < 16; i++) nameBuf.put((byte) 0);
        }
        db.columnDataManager().writeColumn("demo", "users", "name", nameBuf.array(), 16);
        System.out.println("✓ Inserted 3 user names");

        boolean[] active = {true, true, false};
        java.nio.ByteBuffer activeBuf = java.nio.ByteBuffer.allocate(active.length);
        for (boolean a : active) activeBuf.put(a ? (byte) 1 : (byte) 0);
        db.columnDataManager().writeColumn("demo", "users", "active", activeBuf.array(), 1);
        System.out.println("✓ Inserted 3 active flags");

        // ── Read back ──
        System.out.println("\n--- Schema ---");
        System.out.println("  Namespaces: " + db.namespaces());
        System.out.println("  Tables:     " + db.tables("demo"));
        System.out.println("  Columns:    " + db.columns("demo", "users"));

        System.out.println("\n--- Fragment Counts ---");
        System.out.println("  id column:     " + db.fragmentCount("demo", "users", "id") + " fragments");
        System.out.println("  name column:   " + db.fragmentCount("demo", "users", "name") + " fragments");
        System.out.println("  active column: " + db.fragmentCount("demo", "users", "active") + " fragments");

        // ── Snapshot ──
        db.createSnapshot("v1");
        System.out.println("\n✓ Snapshot 'v1' created");

        // Insert more data and take another snapshot
        int[] moreIds = {4, 5};
        java.nio.ByteBuffer moreBuf = java.nio.ByteBuffer.allocate(moreIds.length * 4);
        for (int id : moreIds) moreBuf.putInt(id);
        db.columnDataManager().writeColumn("demo", "users", "id", moreBuf.array(), 4);
        System.out.println("✓ Inserted 2 more users (total: 5)");
        db.createSnapshot("v2");

        System.out.println("\n--- Snapshots ---");
        for (var snap : db.snapshots()) {
            System.out.println("  " + snap + ": " + db.fragmentCount(snap, "demo", "users", "id") + " id fragments");
        }

        db.dropSnapshot("v1");
        System.out.println("✓ Snapshot 'v1' dropped");

        store.close();
        System.out.println("\nSimple server demo completed.");
    }

    public static void runDemo() throws Exception { main(new String[0]); }
}
