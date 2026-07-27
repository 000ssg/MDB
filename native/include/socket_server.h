#pragma once
#include "fragment_store.h"
#include "fragment_cache.h"
#include "compressor.h"
#include "mdb_types.h"
#include "tx_manager.h"
#include <atomic>
#include <memory>
#include <thread>
#include <vector>
#include <string>
#include <cstdint>

namespace mdb {

/**
 * Socket-based fragment server. Handles TCP (streaming, reliable) and UDP
 * (datagram, unreliable — restricted to fragments that fit in one datagram ~60KB).
 *
 * Wire format (request and response share the same 512-byte header layout as
 * the shmem command slot, defined in shmem_layout.h):
 *   [0..511]   Command/response header (same offsets as slot)
 *   [512..]    Optional payload bytes (SAVE: fragment data; LOAD response: fragment data)
 *
 * The server reads the global compression mode from its Config; clients do not
 * choose per-request (to keep the protocol identical to shmem).
 *
 * Startup: call start() — non-blocking, spawns acceptor/worker threads.
 * Shutdown: call stop() — signals threads, joins them.
 */
class SocketServer {
public:
    struct Config {
        std::string basePath;
        int tcpPort         = 0;    // 0 = OS-assigned, -1 = disabled
        int udpPort         = 0;    // 0 = OS-assigned, -1 = disabled
        CompressionMode compressionMode = CompressionMode::SERVER_SIDE;
        int workerThreads   = 8;    // TCP connection handler threads
        CacheConfig cacheConfig;    // defaults: all caches disabled
    };

    explicit SocketServer(Config cfg);
    ~SocketServer();

    /** Bind sockets and spawn threads. Prints bound port(s) to stdout. */
    int start();

    /** Signal all threads to stop and join. */
    void stop();

    int boundTcpPort() const { return boundTcpPort_; }
    int boundUdpPort() const { return boundUdpPort_; }

private:
    Config                           cfg_;
    std::shared_ptr<FragmentStore>   store_;
    CachingFragmentStore*            cachingStore_ = nullptr; // non-owning view if caching
    TxManager                        txManager_;
    std::atomic<bool> running_{false};

    int tcpFd_ = -1;
    int udpFd_ = -1;
    int boundTcpPort_ = 0;
    int boundUdpPort_ = 0;

    std::thread tcpAcceptorThread_;
    std::thread udpThread_;

    void tcpAcceptorLoop();
    void handleTcpClient(int clientFd);
    void udpLoop();

    void processRequest(const uint8_t* reqHeader, const std::vector<uint8_t>& payload,
                        uint8_t* respHeader, std::vector<uint8_t>& respPayload);

    static bool readAll(int fd, void* buf, size_t n);
    static bool writeAll(int fd, const void* buf, size_t n);
    static int32_t readInt32(const uint8_t* base, size_t off);
    static int64_t readInt64(const uint8_t* base, size_t off);
    static void writeInt32(uint8_t* base, size_t off, int32_t v);
    static void writeInt64(uint8_t* base, size_t off, int64_t v);
    static std::string readString(const uint8_t* base, size_t off);
    static FragmentPath readFragmentPath(const uint8_t* header);
    static int bindSocket(int port, int type); // type = SOCK_STREAM or SOCK_DGRAM
    static int getActualPort(int fd);
};

} // namespace mdb
