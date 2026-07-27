package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.cache.CachingFragmentStore;

import java.io.*;
import java.nio.file.Path;

/**
 * Orchestrates all Java server components: shmem, TCP, and UDP.
 */
public class JavaMdbServer implements Closeable {

    private final JavaShmemServer shmemServer;
    private final JavaTcpServer tcpServer;          // null if disabled
    private final JavaUdpServer udpServer;          // null if disabled
    private final CachingFragmentStore sharedStore; // closed on close()

    private JavaMdbServer(JavaShmemServer shmemServer, JavaTcpServer tcpServer,
                          JavaUdpServer udpServer, CachingFragmentStore sharedStore) {
        this.shmemServer = shmemServer;
        this.tcpServer = tcpServer;
        this.udpServer = udpServer;
        this.sharedStore = sharedStore;
    }

    /** Start all components. Initializes shmem and starts worker threads. */
    public void start() throws IOException {
        shmemServer.initialize();
        shmemServer.start();
        if (tcpServer != null) tcpServer.start();
        if (udpServer != null) udpServer.start();
    }

    public int boundTcpPort() { return tcpServer != null ? tcpServer.boundPort() : -1; }
    public int boundUdpPort() { return udpServer != null ? udpServer.boundPort() : -1; }

    public void waitUntilStopped() { shmemServer.waitUntilStopped(); }

    @Override
    public void close() {
        if (tcpServer != null) try { tcpServer.close(); } catch (Exception ignored) {}
        if (udpServer != null) try { udpServer.close(); } catch (Exception ignored) {}
        shmemServer.close();
        // Close shared store after all servers are shut down
        if (sharedStore != null) try { sharedStore.close(); } catch (Exception ignored) {}
    }

    // ── Builder ───────────────────────────────────────────────────────────────

    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private String shmemPath;
        private String basePath;
        private int commandSlots = MdbConfig.DEFAULT_COMMAND_SLOTS;
        private long arenaSize = MdbConfig.DEFAULT_ARENA_SIZE;
        private int rowsPerFragment = MdbConfig.DEFAULT_ROWS_PER_FRAGMENT;
        private CompressionMode compressionMode = CompressionMode.SERVER_SIDE;
        private TransactionMode txMode = TransactionMode.NONE;
        private int tcpPort = -1;
        private int udpPort = -1;
        private CacheConfig cacheConfig = CacheConfig.defaults();
        private int workerThreads = Runtime.getRuntime().availableProcessors();

        public Builder shmemPath(String v)     { shmemPath = v; return this; }
        public Builder basePath(String v)      { basePath = v; return this; }
        public Builder commandSlots(int v)     { commandSlots = v; return this; }
        public Builder arenaSize(long v)       { arenaSize = v; return this; }
        public Builder rowsPerFragment(int v)  { rowsPerFragment = v; return this; }
        public Builder compressionMode(CompressionMode v) { compressionMode = v; return this; }
        public Builder txMode(TransactionMode v) { txMode = v; return this; }
        public Builder tcpPort(int v)          { tcpPort = v; return this; }
        public Builder udpPort(int v)          { udpPort = v; return this; }
        public Builder cacheConfig(CacheConfig v) { cacheConfig = v; return this; }
        public Builder workerThreads(int v)    { workerThreads = v; return this; }

        public JavaMdbServer build() {
            Path base = Path.of(basePath);

            // Create ONE shared store for all server components
            FileFragmentStore fileStore = new FileFragmentStore(base);
            CachingFragmentStore sharedStore = new CachingFragmentStore(fileStore, cacheConfig, base);

            // Shared tx handler (needed by shmem, tcp, udp)
            FileTableDescriptorStore tds = fileStore.tableDescriptorStore();
            JavaTxHandler txHandler = new JavaTxHandler(sharedStore, fileStore, tds);

            JavaShmemServer.Config cfg = JavaShmemServer.Config.builder()
                .shmemPath(shmemPath)
                .basePath(basePath)
                .commandSlots(commandSlots)
                .arenaSize(arenaSize)
                .rowsPerFragment(rowsPerFragment)
                .compressionMode(compressionMode)
                .txMode(txMode)
                .workerThreads(workerThreads)
                .cacheConfig(cacheConfig)
                .build();

            JavaTcpServer tcp = null;
            JavaUdpServer udp = null;
            if (tcpPort >= 0) tcp = new JavaTcpServer(tcpPort, sharedStore, fileStore, txHandler, compressionMode);
            if (udpPort >= 0) udp = new JavaUdpServer(udpPort, sharedStore, fileStore, txHandler, compressionMode);

            // Pass sharedStore to shmem server so all three share the same store
            JavaShmemServer shmem = new JavaShmemServer(cfg, sharedStore);
            return new JavaMdbServer(shmem, tcp, udp, sharedStore);
        }
    }
}
