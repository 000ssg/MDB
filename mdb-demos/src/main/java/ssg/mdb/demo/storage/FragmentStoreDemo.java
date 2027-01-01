package ssg.mdb.demo.storage;

import ssg.mdb.api.*;
import ssg.mdb.core.DatabaseImpl;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Demonstrates MDB file-based fragment store:
 * creates a persistent database, writes fragments to disk,
 * and reads them back via the FileFragmentStore.
 */
public final class FragmentStoreDemo {

    private FragmentStoreDemo() {}

    public static void main(String[] args) throws Exception {
        System.out.println("--- MDB Fragment Store Demo ---");

        Path tmpDir = Files.createTempDirectory("mdb-fragment-demo-");
        System.out.println("✓ Working directory: " + tmpDir);

        // Create file-backed fragment store
        var fileStore = new FileFragmentStore(tmpDir);
        var config = MdbConfig.defaults(tmpDir.toString())
                .withRowsPerFragment(10);
        var db = new DatabaseImpl(fileStore, config);

        // Set up schema
        db.createNamespace("persist");
        db.createTable("persist", "items");
        db.createColumn("persist", "items", "name");
        db.createColumn("persist", "items", "price");

        // Write data
        var nameData = encodeTextRows(
                new String[]{"Widget", "Gadget", "Doohickey"}
        );
        db.columnDataManager().writeColumn("persist", "items", "name",
                nameData, 16);

        var priceData = new double[]{9.99, 24.99, 4.50};
        java.nio.ByteBuffer pbuf = java.nio.ByteBuffer.allocate(priceData.length * 8);
        for (double p : priceData) pbuf.putDouble(p);
        db.columnDataManager().writeColumn("persist", "items", "price",
                pbuf.array(), 8);

        System.out.println("✓ 3 items persisted to disk");
        System.out.println("  name column: " + nameData.length + " bytes (3 rows × 16 bytes)");
        System.out.println("  price column: " + pbuf.array().length + " bytes (3 rows × 8 bytes)");

        // Create snapshot
        db.createSnapshot("inventory-v1");
        System.out.println("✓ Snapshot 'inventory-v1' created");

        // Update and create new snapshot
        double[] newPrices = {12.99, 24.99, 4.50};
        java.nio.ByteBuffer pbuf2 = java.nio.ByteBuffer.allocate(newPrices.length * 8);
        for (double p : newPrices) pbuf2.putDouble(p);
        db.columnDataManager().writeColumn("persist", "items", "price",
                pbuf2.array(), 8);
        db.createSnapshot("inventory-v2");
        System.out.println("✓ Price updated, snapshot 'inventory-v1' → 'inventory-v2'");

        // List snapshots
        System.out.println("\n--- Fragments per snapshot ---");
        for (var snap : db.snapshots()) {
            System.out.println("  " + snap + ": "
                    + db.fragmentCount(snap, "persist", "items", "name") + " name, "
                    + db.fragmentCount(snap, "persist", "items", "price") + " price");
        }

        // Close and show on-disk files
        db.dropSnapshot("inventory-v1");
        fileStore.close();

        System.out.println("\n✓ File-based fragment store demo completed.");
    }


    private static byte[] encodeTextRows(String[] values) {
        int width = 16;
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(values.length * width);
        for (String v : values) {
            byte[] bytes = v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            buf.put(bytes);
            for (int i = bytes.length; i < width; i++) buf.put((byte) 0);
        }
        return buf.array();
    }


    public static void runDemo() throws Exception { main(new String[0]); }
}
