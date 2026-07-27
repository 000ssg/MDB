#include "shmem_server.h"
#include "socket_server.h"
#include "distributed_server.h"
#include "fragment_cache.h"
#include <iostream>
#include <string>
#include <csignal>
#include <cstdlib>
#include <thread>
#include <memory>

#include <unistd.h>
#include <signal.h>

static mdb::ShmemServer*        g_shmemServer   = nullptr;
static mdb::SocketServer*       g_socketServer  = nullptr;
static mdb::DistributedServer*  g_distServer    = nullptr;

static void onSignal(int) {
    if (g_distServer)   g_distServer->stop();
    if (g_shmemServer)  g_shmemServer->stop();
    if (g_socketServer) g_socketServer->stop();
}

static std::string getArg(int argc, char** argv, const std::string& name, const std::string& def) {
    for (int i = 1; i + 1 < argc; i++) {
        if (argv[i] == name) return argv[i + 1];
    }
    return def;
}

static bool hasFlag(int argc, char** argv, const std::string& name) {
    for (int i = 1; i < argc; i++) {
        if (std::string(argv[i]) == name) return true;
    }
    return false;
}

int main(int argc, char** argv) {
    // Parse shared shmem / storage args
    std::string shmemPath   = getArg(argc, argv, "--shmem",              "/tmp/mdb_shmem");
    std::string basePath    = getArg(argc, argv, "--base",               "/tmp/mdb");
    int slots               = std::stoi(getArg(argc, argv, "--slots",    "16"));
    uint64_t arenaSize      = std::stoull(getArg(argc, argv, "--arena",  std::to_string(256ULL * 1024 * 1024)));
    int rowsPerFrag         = std::stoi(getArg(argc, argv, "--rows-per-fragment", "65535"));
    std::string comp        = getArg(argc, argv, "--compression",        "server_side");
    mdb::CompressionMode compressionMode =
        (comp == "client_side") ? mdb::CompressionMode::CLIENT_SIDE
                              : mdb::CompressionMode::SERVER_SIDE;

    // Transaction mode
    std::string txModeStr = getArg(argc, argv, "--tx-mode", "none");
    mdb::TransactionMode txMode = mdb::TransactionMode::NONE;
    if (txModeStr == "client") txMode = mdb::TransactionMode::CLIENT_SIDE;
    else if (txModeStr == "server") txMode = mdb::TransactionMode::SERVER_SIDE;

    // Socket port args: -1 = disabled
    int tcpPort   = std::stoi(getArg(argc, argv, "--tcp-port",   "-1"));
    int udpPort   = std::stoi(getArg(argc, argv, "--udp-port",   "-1"));
    int coordPort = std::stoi(getArg(argc, argv, "--coord-port", "-1"));

    // Cache configuration
    mdb::CacheConfig cacheConfig;
    cacheConfig.writeCacheEnabled      = hasFlag(argc, argv, "--cache-write");
    cacheConfig.readCacheEnabled       = hasFlag(argc, argv, "--cache-read");
    cacheConfig.flushQueueMaxFragments = std::stoi(getArg(argc, argv, "--cache-queue-max", "256"));
    cacheConfig.flushQueueTimeoutMs    = std::stoi(getArg(argc, argv, "--cache-queue-ms",  "500"));
    cacheConfig.packingEnabled         = hasFlag(argc, argv, "--cache-packing");
    cacheConfig.packMinFragments       = std::stoi(getArg(argc, argv, "--cache-pack-min",  "8"));
    cacheConfig.packMaxSizeBytes       = std::stoll(getArg(argc, argv, "--cache-pack-max", "16777216"));
    cacheConfig.readCacheMaxEntries    = std::stoi(getArg(argc, argv, "--cache-read-entries", "1024"));
    cacheConfig.readCacheMaxBytes      = std::stoll(getArg(argc, argv, "--cache-read-bytes",  "67108864"));
    cacheConfig.readCacheTtlMs         = std::stoi(getArg(argc, argv, "--cache-read-ttl",    "30000"));

    // Decide whether to start shmem: disabled only if caller explicitly passes --no-shmem
    bool useShmem = true;
    for (int i = 1; i < argc; i++) {
        if (std::string(argv[i]) == "--no-shmem") { useShmem = false; break; }
    }

    std::signal(SIGINT,  onSignal);
    std::signal(SIGTERM, onSignal);

    std::unique_ptr<mdb::ShmemServer>       shmemServer;
    std::unique_ptr<mdb::SocketServer>      socketServer;
    std::unique_ptr<mdb::DistributedServer> distServer;
    std::thread shmemThread;

    if (useShmem) {
        mdb::ShmemServer::Config cfg;
        cfg.shmemPath       = shmemPath;
        cfg.basePath        = basePath;
        cfg.commandSlots    = slots;
        cfg.arenaSize       = arenaSize;
        cfg.rowsPerFragment = rowsPerFrag;
        cfg.compressionMode = compressionMode;
        cfg.txMode          = txMode;
        cfg.cacheConfig     = cacheConfig;

        shmemServer = std::make_unique<mdb::ShmemServer>(cfg);
        g_shmemServer = shmemServer.get();

        if (int rc = shmemServer->initialize(); rc != 0) {
            std::cerr << "[mdb-server] initialize() failed: " << rc << std::endl;
            return 1;
        }

        shmemThread = std::thread([&]() { shmemServer->run(); });
    }

    if (tcpPort >= 0 || udpPort >= 0) {
        mdb::SocketServer::Config sCfg;
        sCfg.basePath        = basePath;
        sCfg.tcpPort         = tcpPort;
        sCfg.udpPort         = udpPort;
        sCfg.compressionMode = compressionMode;
        sCfg.cacheConfig     = cacheConfig;

        socketServer = std::make_unique<mdb::SocketServer>(sCfg);
        g_socketServer = socketServer.get();

        if (int rc = socketServer->start(); rc != 0) {
            std::cerr << "[mdb-server] SocketServer::start() failed: " << rc << std::endl;
            if (shmemThread.joinable()) { shmemServer->stop(); shmemThread.join(); }
            return 2;
        }
    }

    // Start distributed coordination server if --coord-port is specified
    if (coordPort >= 0) {
        auto distStore = std::make_shared<mdb::FileFragmentStore>(basePath);
        distServer = std::make_unique<mdb::DistributedServer>(basePath, coordPort, distStore);
        g_distServer = distServer.get();
        if (int rc = distServer->start(); rc != 0) {
            std::cerr << "[mdb-server] DistributedServer start failed: " << rc << std::endl;
        }
    }

    if (!useShmem && (tcpPort >= 0 || udpPort >= 0)) {
        // No shmem: block until signal
        sigset_t mask;
        sigemptyset(&mask);
        sigaddset(&mask, SIGINT);
        sigaddset(&mask, SIGTERM);
        int sig = 0;
        sigprocmask(SIG_BLOCK, &mask, nullptr);
        sigwait(&mask, &sig);
        if (socketServer) socketServer->stop();
    } else if (shmemThread.joinable()) {
        shmemThread.join();
        if (socketServer) socketServer->stop();
    }

    return 0;
}
