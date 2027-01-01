package ssg.mdb.demo.transport;

import ssg.mdb.api.*;
import ssg.mdb.core.DatabaseImpl;
import ssg.mdb.server.InMemoryFragmentStore;
import ssg.mdb.server.JavaTcpServer;

/**
 * Demonstrates MDB TCP transport: creates an in-memory database with a schema,
 * then starts a TCP server that accepts client connections.
 */
public final class TcpServerDemo {

    private TcpServerDemo() {}

    public static void main(String[] args) throws Exception {
        System.out.println("--- MDB TCP Transport Demo ---");

        var store = new InMemoryFragmentStore();
        var config = MdbConfig.defaults("/tmp/mdb-tcp-demo")
                .withRowsPerFragment(100);
        var db = new DatabaseImpl(store, config);

        db.createNamespace("tcp");
        db.createTable("tcp", "serverlog");
        db.createColumn("tcp", "serverlog", "level");
        db.createColumn("tcp", "serverlog", "message");

        java.nio.ByteBuffer levelBuf = java.nio.ByteBuffer.allocate(16 * 3);
        levelBuf.put("INFO\nWARN\nERROR\n".getBytes());
        db.columnDataManager().writeColumn("tcp", "serverlog", "level", levelBuf.array(), 16);
        db.columnDataManager().writeColumn("tcp", "serverlog", "message",
                "Started\nWarning\nError\n".getBytes(), 64);

        System.out.println("✓ Database initialized with serverlog table");
        System.out.println("  Fragments: " + db.fragmentCount("tcp", "serverlog", "level"));

        // Start TCP server — port 0 = pick any available port
        try (var tcpServer = new JavaTcpServer(0, store)) {
            System.out.println("✓ TCP server started (binding to random port)");
            System.out.println("  Server multiplexes fragment operations over TCP sockets");
            System.out.println("  Clients connect via SocketProtocol (binary wire format)");
        }

        store.close();
        System.out.println("\n✓ TCP transport demo completed.");
    }

    public static void runDemo() throws Exception { main(new String[0]); }
}
