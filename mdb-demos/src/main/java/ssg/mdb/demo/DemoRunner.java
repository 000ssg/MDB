package ssg.mdb.demo;

import ssg.mdb.demo.server.SimpleServerDemo;
import ssg.mdb.demo.transport.TcpServerDemo;
import ssg.mdb.demo.transport.ShmemServerDemo;
import ssg.mdb.demo.storage.FragmentStoreDemo;
import ssg.mdb.demo.storage.TransactionDemo;
import ssg.mdb.demo.storage.CompressionDemo;

/**
 * Entry point for running all MDB demos.
 */
public final class DemoRunner {

    private DemoRunner() {}

    public static void runAll() {
        System.out.println("╔══════════════════════════════════════════════════════════╗");
        System.out.println("║              MDB Demo Suite — v0.2.0                    ║");
        System.out.println("║       Memory Database Framework Demonstrations          ║");
        System.out.println("╚══════════════════════════════════════════════════════════╝");
        System.out.println();

        run("Simple Server", SimpleServerDemo::runDemo);
        run("TCP Transport", TcpServerDemo::runDemo);
        run("Shared Memory", ShmemServerDemo::runDemo);
        run("Transaction", TransactionDemo::runDemo);
        run("Fragment Store", FragmentStoreDemo::runDemo);
        run("Compression", CompressionDemo::runDemo);

        System.out.println();
        System.out.println("All demos completed.");
    }

    public static void run(String name) {
        switch (name.toLowerCase()) {
            case "server" -> { try { SimpleServerDemo.main(new String[0]); } catch (Exception e) { e.printStackTrace(); } }
            case "tcp" -> { try { TcpServerDemo.main(new String[0]); } catch (Exception e) { e.printStackTrace(); } }
            case "shmem" -> { try { ShmemServerDemo.main(new String[0]); } catch (Exception e) { e.printStackTrace(); } }
            case "transaction" -> { try { TransactionDemo.main(new String[0]); } catch (Exception e) { e.printStackTrace(); } }
            case "fragment" -> { try { FragmentStoreDemo.main(new String[0]); } catch (Exception e) { e.printStackTrace(); } }
            case "compression" -> { try { CompressionDemo.main(new String[0]); } catch (Exception e) { e.printStackTrace(); } }
            default -> System.out.println("Unknown demo: " + name);
        }
    }

    private interface Demo { void demo() throws Exception; }

    private static void run(String name, Demo d) {
        System.out.println("--- " + name + " ---");
        try { d.demo(); } catch (Exception e) {
            System.err.println("  ERROR: " + e.getMessage());
            e.printStackTrace(System.err);
        }
        System.out.println();
    }

    public static void main(String[] args) {
        if (args.length > 0) {
            try { run(args[0]); } catch (Exception e) { System.err.println("ERROR: " + e.getMessage()); }
        } else {
            runAll();
        }
    }
}
