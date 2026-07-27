#pragma once
#include "mdb_types.h"
#include "fragment_store.h"
#include "fragment_cache.h"
#include "compressor.h"
#include "tx_manager.h"
#include <memory>
#include <string>
#include <atomic>
#include <cstdint>
#include <thread>
#include <vector>

namespace mdb {

/**
 * IPC daemon that services fragment commands from shared memory.
 * Attach to an existing shared memory segment, then call run().
 */
class ShmemServer {
public:
    struct Config {
        std::string shmemPath;          // full file path, e.g. "/tmp/mdb_shmem"
        std::string basePath;           // fragment file root
        int         commandSlots = 16;
        uint64_t    arenaSize    = 256ULL * 1024 * 1024;
        int         rowsPerFragment = 65535;
        CompressionMode compressionMode = CompressionMode::SERVER_SIDE;
        Algorithm   algorithm = Algorithm::LZ4;
        TransactionMode txMode = TransactionMode::NONE;
        CacheConfig cacheConfig;        // defaults: all caches disabled
    };

    explicit ShmemServer(Config cfg);
    ~ShmemServer();

    /** Create and initialize the shared memory segment. Called once at startup. */
    int initialize();

    /** Main event loop. Blocks until SHUTDOWN command or stop() is called. */
    void run();

    void stop();

private:
    Config                           cfg_;
    std::shared_ptr<FragmentStore>   store_;
    CachingFragmentStore*            cachingStore_ = nullptr; // non-owning view if caching
    TxManager                        txManager_;
    uint8_t*        mem_  = nullptr;
    size_t          memSize_ = 0;
    std::atomic<bool> running_{false};
    int             shmFd_ = -1;

    uint8_t* slotPtr(int idx);
    uint8_t* arenaPtr();
    uint64_t arenaOffset() const;

    void processSlot(int idx);
    void workerLoop();

    static void writeInt32(uint8_t* base, size_t off, int32_t v);
    static void writeInt64(uint8_t* base, size_t off, int64_t v);
    static int32_t readInt32(const uint8_t* base, size_t off);
    static int64_t readInt64(const uint8_t* base, size_t off);
    static std::string readString(const uint8_t* base, size_t off);
    static void writeString(uint8_t* base, size_t off, const std::string& s);

    FragmentPath readFragmentPath(const uint8_t* slot);
};

} // namespace mdb
