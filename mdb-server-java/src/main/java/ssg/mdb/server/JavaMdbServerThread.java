package ssg.mdb.server;

import java.io.IOException;

/**
 * Starts a {@link JavaMdbServer} in a background thread (no subprocess).
 *
 * <p>Useful in integration tests: starts the server in-process,
 * avoiding classpath and subprocess management issues.
 */
public class JavaMdbServerThread implements AutoCloseable {

    private final JavaMdbServer server;
    private Thread serverThread;

    public JavaMdbServerThread(JavaMdbServer server) {
        this.server = server;
    }

    public void start() throws IOException {
        server.start();
        serverThread = new Thread(() -> server.waitUntilStopped(), "mdb-java-server-main");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    /**
     * Spin-poll until the shmem file appears at {@code shmemPath}, up to {@code timeoutMs}.
     * The shmem file is created by {@link JavaMdbServer#start()} — this simply waits for
     * the file to be visible on the filesystem (the server writes the header immediately).
     *
     * @param shmemPath  absolute path to the shmem file
     * @param timeoutMs  maximum wait in milliseconds
     * @throws ssg.mdb.api.MdbException if the file does not appear within the timeout
     */
    public void awaitReady(String shmemPath, long timeoutMs) throws ssg.mdb.api.MdbException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (java.nio.file.Files.exists(java.nio.file.Path.of(shmemPath))) return;
            try { Thread.sleep(10); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ssg.mdb.api.MdbException("Interrupted while awaiting server ready");
            }
        }
        throw new ssg.mdb.api.MdbException("JavaMdbServer did not create shmem file within " + timeoutMs + " ms: " + shmemPath);
    }

    public int boundTcpPort() { return server.boundTcpPort(); }
    public int boundUdpPort() { return server.boundUdpPort(); }

    @Override
    public void close() throws Exception {
        server.close();
        if (serverThread != null) serverThread.join(5_000);
    }
}
