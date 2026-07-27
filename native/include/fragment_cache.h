#pragma once
#include "fragment_store.h"
#include "mdb_types.h"
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <filesystem>
#include <list>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace mdb {

/**
 * Configuration for the C++ fragment caching layer.
 * Mirrors Java CacheConfig semantics exactly.
 */
struct CacheConfig {
    bool     writeCacheEnabled      = false;
    int      flushQueueMaxFragments = 256;
    int      flushQueueTimeoutMs    = 500;
    bool     packingEnabled         = true;
    int      packMinFragments       = 8;
    int64_t  packMaxSizeBytes       = 16LL * 1024 * 1024;
    bool     readCacheEnabled       = false;
    int      readCacheMaxEntries    = 1024;
    int64_t  readCacheMaxBytes      = 64LL * 1024 * 1024;
    int      readCacheTtlMs         = 30000;

    /** All caches disabled (default). */
    static CacheConfig disabled() { return {}; }

    /** Both read and write caches enabled with defaults. */
    static CacheConfig defaults() {
        CacheConfig c;
        c.writeCacheEnabled = true;
        c.readCacheEnabled  = true;
        return c;
    }
};

// ─── pack file format constants ──────────────────────────────────────────────
//
// Compatible with Java PackFormat v2 / PackFileWriter / PackFileReader.
//
// Header (16 bytes):
//   [0..7]  magic   = "MDB_PACK" as LE int64 = 0x4B434150_5F42444D
//   [8..11] version = 2 (LE int32)
//   [12..15] count  = N (LE int32)
//
// Index section: N × 200-byte entries (fragmentId is now 8-byte LE int64)
//   [+0  .. +63]  snapshot    (64 bytes, null-padded UTF-8)
//   [+64 .. +95]  namespace   (32 bytes, null-padded UTF-8)
//   [+96 .. +127] table       (32 bytes, null-padded UTF-8)
//   [+128.. +159] column      (32 bytes, null-padded UTF-8)
//   [+160.. +167] fragmentId  (LE int64)
//   [+168.. +175] dataOffset  (LE int64, from start of data section)
//   [+176.. +183] dataSize    (LE int64, byte length)
//   [+184.. +191] origSize    (LE int64, 0 when uncompressed)
//   [+192.. +195] algorithm   (LE int32)
//   [+196]        compressed  (byte, 0=no 1=yes)
//   [+197.. +199] padding     (3 bytes, zeros)
//
// Data section: concatenated fragment bytes (no alignment padding)

static constexpr uint64_t PACK_MAGIC   = 0x4B434150'5F42444DUL; // "MDB_PACK" LE
static constexpr int32_t  PACK_VERSION = 2;
static constexpr int      PACK_HEADER_SIZE = 16;
static constexpr int      PACK_ENTRY_SIZE  = 200;

// Entry field offsets from entry start
static constexpr int PENT_SNAPSHOT   = 0;
static constexpr int PENT_NAMESPACE  = 64;
static constexpr int PENT_TABLE      = 96;
static constexpr int PENT_COLUMN     = 128;
static constexpr int PENT_FRAG_ID   = 160;  // 8 bytes LE int64
static constexpr int PENT_DATA_OFF  = 168;
static constexpr int PENT_DATA_SIZE = 176;
static constexpr int PENT_ORIG_SIZE = 184;
static constexpr int PENT_ALGORITHM = 192;
static constexpr int PENT_COMPRESSED= 196;


/**
 * Write-behind + read-LRU cache decorator for any FragmentStore.
 *
 * Semantics mirror Java CachingFragmentStore:
 *  - save()   → enqueue into write queue; a background thread flushes
 *  - load()   → check read cache, then delegate; populate read cache on miss
 *  - remove() → remove from queues/caches, then delegate
 *  - exists() → check write queue / read cache first, then delegate
 *
 * flush()              — drain all pending writes immediately (blocking)
 * flushSnapshot(snap)  — drain only fragments whose snapshot matches (used pre-commit)
 * close()              — flush all, stop background thread
 */
class CachingFragmentStore : public FragmentStore {
public:
    CachingFragmentStore(std::shared_ptr<FragmentStore> delegate,
                         CacheConfig                    cfg,
                         std::filesystem::path          basePath);
    ~CachingFragmentStore() override;

    // FragmentStore interface
    int  save(const FragmentPath& fp, const uint8_t* data, size_t size) override;
    std::vector<uint8_t> load(const FragmentPath& fp) override;
    int  remove(const FragmentPath& fp) override;
    bool exists(const FragmentPath& fp) override;

    // FragmentStore search — flushes snapshot first, then delegates
    std::vector<int64_t> searchFragments(
        const std::string& snapshot,
        const std::string& ns,
        const std::string& table,
        const std::vector<std::string>& columns,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2) override;

    // Cache control
    void flush();
    void flushSnapshot(const std::string& snapshot);
    void close();

private:
    // ── write queue entry ──
    struct WriteEntry {
        FragmentPath          fp;
        std::vector<uint8_t>  data;
    };

    // ── read cache entry ──
    struct ReadEntry {
        std::vector<uint8_t>                      data;
        std::chrono::steady_clock::time_point     insertedAt;
    };

    std::shared_ptr<FragmentStore>  delegate_;
    CacheConfig                     cfg_;
    std::filesystem::path           basePath_;

    // write queue
    std::mutex              wqMutex_;
    std::condition_variable wqCv_;
    std::deque<WriteEntry>  writeQueue_;
    std::thread             flushThread_;
    std::atomic<bool>       stopping_{false};

    // read LRU: list of keys in access order (front = most recent)
    std::mutex                                           rcMutex_;
    std::list<std::string>                               rcOrder_;   // LRU list
    std::unordered_map<std::string, std::pair<
        std::list<std::string>::iterator, ReadEntry>>    rcMap_;
    int64_t                                              rcBytes_{0};

    // helpers
    static std::string cacheKey(const FragmentPath& fp);
    void   backgroundFlushLoop();
    void   flushEntries(std::deque<WriteEntry> entries);
    void   flushAsIndividual(const std::deque<WriteEntry>& entries);
    void   flushAsPack(const std::deque<WriteEntry>& entries);
    void   rcPut(const std::string& key, std::vector<uint8_t> data);
    void   rcGet(const std::string& key, std::vector<uint8_t>& out, bool& hit);
    void   rcEvict();
    void   rcRemove(const std::string& key);
    bool   rcExpired(const ReadEntry& e) const;
};

} // namespace mdb
