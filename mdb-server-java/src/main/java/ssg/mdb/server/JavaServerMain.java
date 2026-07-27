package ssg.mdb.server;

import ssg.mdb.api.CompressionMode;
import ssg.mdb.api.TransactionMode;
import ssg.mdb.cache.CacheConfig;

/**
 * Command-line entry point for the pure Java mdb server.
 *
 * <p>JVM argument required:
 * {@code --add-opens java.base/sun.nio.ch=ALL-UNNAMED}
 *
 * <p>See doc/JAVA_VS_CPP_SERVER.md for usage and comparison with the C++ server.
 */
public class JavaServerMain {

    public static void main(String[] args) throws Exception {
        // Defaults
        String shmemPath = null;
        String basePath = null;
        int slots = 16;
        long arena = 256L * 1024 * 1024;
        int rowsPerFragment = 65535;
        String compression = "cpp_side";
        String txMode = "none";
        int tcpPort = -1;
        int udpPort = -1;
        int workers = Runtime.getRuntime().availableProcessors();
        int cacheFlushSize = CacheConfig.DEFAULT_FLUSH_QUEUE_MAX;
        long cacheFlushTimeoutMs = CacheConfig.DEFAULT_FLUSH_TIMEOUT_MS;
        boolean cachePacking = true;
        int cacheReadMaxEntries = CacheConfig.DEFAULT_READ_CACHE_MAX_ENTRIES;
        int cacheReadMaxMb = (int)(CacheConfig.DEFAULT_READ_CACHE_MAX_BYTES / (1024 * 1024));
        long cacheReadTtlMs = CacheConfig.DEFAULT_READ_CACHE_TTL_MS;
        boolean noCache = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--shmem"               -> shmemPath = args[++i];
                case "--base"                -> basePath = args[++i];
                case "--slots"               -> slots = Integer.parseInt(args[++i]);
                case "--arena"               -> arena = Long.parseLong(args[++i]);
                case "--rows-per-fragment"   -> rowsPerFragment = Integer.parseInt(args[++i]);
                case "--compression"         -> compression = args[++i];
                case "--tx-mode"             -> txMode = args[++i];
                case "--tcp-port"            -> tcpPort = Integer.parseInt(args[++i]);
                case "--udp-port"            -> udpPort = Integer.parseInt(args[++i]);
                case "--workers"             -> workers = Integer.parseInt(args[++i]);
                case "--cache-flush-size"    -> cacheFlushSize = Integer.parseInt(args[++i]);
                case "--cache-flush-timeout-ms" -> cacheFlushTimeoutMs = Long.parseLong(args[++i]);
                case "--cache-packing"       -> cachePacking = true;
                case "--no-cache-packing"    -> cachePacking = false;
                case "--cache-read-max-entries" -> cacheReadMaxEntries = Integer.parseInt(args[++i]);
                case "--cache-read-max-mb"   -> cacheReadMaxMb = Integer.parseInt(args[++i]);
                case "--cache-read-ttl-ms"   -> cacheReadTtlMs = Long.parseLong(args[++i]);
                case "--no-cache"            -> noCache = true;
                default -> System.err.println("Unknown argument: " + args[i]);
            }
        }

        if (shmemPath == null || basePath == null) {
            System.err.println("Usage: JavaServerMain --shmem <path> --base <path> [options...]");
            System.exit(1);
        }

        CacheConfig cacheConfig = noCache ? CacheConfig.disabled() :
            CacheConfig.defaults()
                .withFlushQueueMaxFragments(cacheFlushSize)
                .withFlushQueueTimeoutMs(cacheFlushTimeoutMs)
                .withPackingEnabled(cachePacking)
                .withReadCacheMaxEntries(cacheReadMaxEntries)
                .withReadCacheMaxBytes((long) cacheReadMaxMb * 1024 * 1024)
                .withReadCacheTtlMs(cacheReadTtlMs);

        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath)
            .basePath(basePath)
            .commandSlots(slots)
            .arenaSize(arena)
            .rowsPerFragment(rowsPerFragment)
            .compressionMode(compression.equalsIgnoreCase("java_side")
                ? CompressionMode.CLIENT_SIDE : CompressionMode.SERVER_SIDE)
            .txMode(switch (txMode.toLowerCase()) {
                case "server" -> TransactionMode.SERVER_SIDE;
                case "client" -> TransactionMode.CLIENT_SIDE;
                default -> TransactionMode.NONE;
            })
            .tcpPort(tcpPort)
            .udpPort(udpPort)
            .workerThreads(workers)
            .cacheConfig(cacheConfig)
            .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("[mdb-java-server] Shutting down...");
            server.close();
        }));

        server.start();
        System.out.println("[mdb-java-server] Started. shmem=" + shmemPath + " base=" + basePath);
        server.waitUntilStopped();
    }
}
