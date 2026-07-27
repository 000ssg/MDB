#include "fragment_cache.h"
#include <cassert>
#include <cstring>
#include <fstream>
#include <iostream>

namespace mdb {
namespace fs = std::filesystem;

// ─── helpers ──────────────────────────────────────────────────────────────────

static void writeLE32(uint8_t* p, int32_t v) {
    std::memcpy(p, &v, 4);
}
static void writeLE64(uint8_t* p, int64_t v) {
    std::memcpy(p, &v, 8);
}
static void writeFixedStr(uint8_t* base, int off, const std::string& s, int fieldLen) {
    std::memset(base + off, 0, static_cast<size_t>(fieldLen));
    int len = std::min(static_cast<int>(s.size()), fieldLen - 1);
    std::memcpy(base + off, s.data(), static_cast<size_t>(len));
}

// ─── CachingFragmentStore ─────────────────────────────────────────────────────

std::string CachingFragmentStore::cacheKey(const FragmentPath& fp) {
    std::string snap = fp.snapshot.empty() ? "_live" : fp.snapshot;
    return snap + "/" + fp.ns + "/" + fp.table + "/" + fp.column
           + "/" + std::to_string(fp.fragmentId);
}

CachingFragmentStore::CachingFragmentStore(std::shared_ptr<FragmentStore> delegate,
                                            CacheConfig                    cfg,
                                            fs::path                       basePath)
    : delegate_(std::move(delegate))
    , cfg_(cfg)
    , basePath_(std::move(basePath))
{
    if (cfg_.writeCacheEnabled) {
        flushThread_ = std::thread([this]() { backgroundFlushLoop(); });
    }
}

CachingFragmentStore::~CachingFragmentStore() {
    close();
}

void CachingFragmentStore::close() {
    if (cfg_.writeCacheEnabled) {
        stopping_.store(true);
        wqCv_.notify_all();
        if (flushThread_.joinable()) flushThread_.join();
    }
}

// ── save ──────────────────────────────────────────────────────────────────────

int CachingFragmentStore::save(const FragmentPath& fp, const uint8_t* data, size_t size) {
    if (cfg_.writeCacheEnabled) {
        WriteEntry e;
        e.fp   = fp;
        e.data.assign(data, data + size);

        std::unique_lock<std::mutex> lk(wqMutex_);
        writeQueue_.push_back(std::move(e));
        if (static_cast<int>(writeQueue_.size()) >= cfg_.flushQueueMaxFragments) {
            wqCv_.notify_one();
        }

        // Also populate read cache so subsequent loads are fast
        if (cfg_.readCacheEnabled) {
            std::string key = cacheKey(fp);
            std::vector<uint8_t> dataCopy(data, data + size);
            lk.unlock();
            rcPut(key, std::move(dataCopy));
        }
        return 0;
    }
    return delegate_->save(fp, data, size);
}

// ── load ──────────────────────────────────────────────────────────────────────

std::vector<uint8_t> CachingFragmentStore::load(const FragmentPath& fp) {
    std::string key = cacheKey(fp);

    // 1. Check read cache
    if (cfg_.readCacheEnabled) {
        std::vector<uint8_t> out;
        bool hit = false;
        rcGet(key, out, hit);
        if (hit) return out;
    }

    // 2. Check write queue
    if (cfg_.writeCacheEnabled) {
        std::lock_guard<std::mutex> lk(wqMutex_);
        // Scan from back (most recent write first)
        for (auto it = writeQueue_.rbegin(); it != writeQueue_.rend(); ++it) {
            if (cacheKey(it->fp) == key) {
                return it->data;
            }
        }
    }

    // 3. Delegate to underlying store
    auto result = delegate_->load(fp);
    if (!result.empty() && cfg_.readCacheEnabled) {
        rcPut(key, result);
    }
    return result;
}

// ── remove ────────────────────────────────────────────────────────────────────

int CachingFragmentStore::remove(const FragmentPath& fp) {
    std::string key = cacheKey(fp);

    // Remove from write queue
    if (cfg_.writeCacheEnabled) {
        std::lock_guard<std::mutex> lk(wqMutex_);
        auto& q = writeQueue_;
        for (auto it = q.begin(); it != q.end(); ) {
            if (cacheKey(it->fp) == key) it = q.erase(it);
            else ++it;
        }
    }

    // Remove from read cache
    if (cfg_.readCacheEnabled) {
        rcRemove(key);
    }

    return delegate_->remove(fp);
}

// ── exists ────────────────────────────────────────────────────────────────────

bool CachingFragmentStore::exists(const FragmentPath& fp) {
    std::string key = cacheKey(fp);

    if (cfg_.readCacheEnabled) {
        std::lock_guard<std::mutex> lk(rcMutex_);
        auto it = rcMap_.find(key);
        if (it != rcMap_.end() && !rcExpired(it->second.second)) return true;
    }

    if (cfg_.writeCacheEnabled) {
        std::lock_guard<std::mutex> lk(wqMutex_);
        for (auto& e : writeQueue_) {
            if (cacheKey(e.fp) == key) return true;
        }
    }

    return delegate_->exists(fp);
}

// ── search ────────────────────────────────────────────────────────────────────

std::vector<int64_t> CachingFragmentStore::searchFragments(
        const std::string& snapshot,
        const std::string& ns,
        const std::string& table,
        const std::vector<std::string>& columns,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2) {
    // Flush pending writes for this snapshot so .sfrag files are on disk
    flushSnapshot(snapshot);
    return delegate_->searchFragments(snapshot, ns, table, columns, op, value1, value2);
}

// ── flush ─────────────────────────────────────────────────────────────────────

void CachingFragmentStore::flush() {
    std::deque<WriteEntry> batch;
    {
        std::lock_guard<std::mutex> lk(wqMutex_);
        batch.swap(writeQueue_);
    }
    if (!batch.empty()) flushEntries(std::move(batch));
}

void CachingFragmentStore::flushSnapshot(const std::string& snapshot) {
    std::deque<WriteEntry> matching;
    std::deque<WriteEntry> remaining;
    {
        std::lock_guard<std::mutex> lk(wqMutex_);
        for (auto& e : writeQueue_) {
            std::string snap = e.fp.snapshot.empty() ? "_live" : e.fp.snapshot;
            if (snap == snapshot || e.fp.snapshot == snapshot) {
                matching.push_back(std::move(e));
            } else {
                remaining.push_back(std::move(e));
            }
        }
        writeQueue_.swap(remaining);
    }
    if (!matching.empty()) flushEntries(std::move(matching));
}

// ── background thread ─────────────────────────────────────────────────────────

void CachingFragmentStore::backgroundFlushLoop() {
    auto timeout = std::chrono::milliseconds(cfg_.flushQueueTimeoutMs);
    while (!stopping_.load(std::memory_order_acquire)) {
        std::deque<WriteEntry> batch;
        {
            std::unique_lock<std::mutex> lk(wqMutex_);
            wqCv_.wait_for(lk, timeout, [this]() {
                return stopping_.load() ||
                       static_cast<int>(writeQueue_.size()) >= cfg_.flushQueueMaxFragments;
            });
            batch.swap(writeQueue_);
        }
        if (!batch.empty()) flushEntries(std::move(batch));
    }
    // Final drain
    flush();
}

// ── flush entries ─────────────────────────────────────────────────────────────

void CachingFragmentStore::flushEntries(std::deque<WriteEntry> entries) {
    if (cfg_.packingEnabled &&
        static_cast<int>(entries.size()) >= cfg_.packMinFragments) {
        // Try to group into packs by total size; if one batch fits, write one pack
        int64_t totalSize = 0;
        for (auto& e : entries) totalSize += static_cast<int64_t>(e.data.size());

        if (totalSize <= cfg_.packMaxSizeBytes) {
            flushAsPack(entries);
        } else {
            // Split into batches that fit
            std::deque<WriteEntry> batch;
            int64_t batchSize = 0;
            for (auto& e : entries) {
                int64_t eSize = static_cast<int64_t>(e.data.size());
                if (batchSize + eSize > cfg_.packMaxSizeBytes && !batch.empty()) {
                    if (static_cast<int>(batch.size()) >= cfg_.packMinFragments) {
                        flushAsPack(batch);
                    } else {
                        flushAsIndividual(batch);
                    }
                    batch.clear();
                    batchSize = 0;
                }
                batchSize += eSize;
                batch.push_back(std::move(e));
            }
            if (!batch.empty()) {
                if (static_cast<int>(batch.size()) >= cfg_.packMinFragments) {
                    flushAsPack(batch);
                } else {
                    flushAsIndividual(batch);
                }
            }
        }
    } else {
        flushAsIndividual(entries);
    }
}

void CachingFragmentStore::flushAsIndividual(const std::deque<WriteEntry>& entries) {
    for (const auto& e : entries) {
        int rc = delegate_->save(e.fp, e.data.data(), e.data.size());
        if (rc != 0) {
            std::cerr << "[CachingFragmentStore] flush individual write failed rc=" << rc << "\n";
        }
    }
}

void CachingFragmentStore::flushAsPack(const std::deque<WriteEntry>& entries) {
    int count = static_cast<int>(entries.size());
    int headerSize = PACK_HEADER_SIZE + count * PACK_ENTRY_SIZE;

    // Compute offsets in data section
    std::vector<int64_t> offsets(count);
    int64_t cursor = 0;
    for (int i = 0; i < count; i++) {
        offsets[i] = cursor;
        cursor += static_cast<int64_t>(entries[i].data.size());
    }

    // Build header + index
    std::vector<uint8_t> header(static_cast<size_t>(headerSize), 0);

    // File header
    writeLE64(header.data() + 0, static_cast<int64_t>(PACK_MAGIC));
    writeLE32(header.data() + 8, PACK_VERSION);
    writeLE32(header.data() + 12, count);

    // Index entries
    for (int i = 0; i < count; i++) {
        const auto& e  = entries[i];
        uint8_t* entry = header.data() + PACK_HEADER_SIZE + i * PACK_ENTRY_SIZE;
        writeFixedStr(entry, PENT_SNAPSHOT,  e.fp.snapshot, 64);
        writeFixedStr(entry, PENT_NAMESPACE, e.fp.ns,       32);
        writeFixedStr(entry, PENT_TABLE,     e.fp.table,    32);
        writeFixedStr(entry, PENT_COLUMN,    e.fp.column,   32);
        writeLE64(entry + PENT_FRAG_ID,  e.fp.fragmentId);
        writeLE64(entry + PENT_DATA_OFF, offsets[i]);
        writeLE64(entry + PENT_DATA_SIZE, static_cast<int64_t>(e.data.size()));
        writeLE64(entry + PENT_ORIG_SIZE, static_cast<int64_t>(e.data.size()));
        writeLE32(entry + PENT_ALGORITHM, 0);
        entry[PENT_COMPRESSED] = 0;
    }

    // Generate unique pack file name based on first fragment path + timestamp
    std::string snap = entries[0].fp.snapshot.empty() ? "_live" : entries[0].fp.snapshot;
    fs::path packDir = basePath_ / snap;
    std::error_code ec;
    fs::create_directories(packDir, ec);

    auto now = std::chrono::steady_clock::now().time_since_epoch().count();
    std::string packName = "pack_" + std::to_string(now) + ".pack";
    fs::path packPath = packDir / packName;

    std::ofstream out(packPath, std::ios::binary | std::ios::trunc);
    if (!out) {
        std::cerr << "[CachingFragmentStore] Cannot create pack file: " << packPath << "\n";
        // Fall back to individual writes
        flushAsIndividual(entries);
        return;
    }

    out.write(reinterpret_cast<const char*>(header.data()), headerSize);
    for (const auto& e : entries) {
        out.write(reinterpret_cast<const char*>(e.data.data()),
                  static_cast<std::streamsize>(e.data.size()));
    }

    if (!out) {
        std::cerr << "[CachingFragmentStore] Error writing pack file: " << packPath << "\n";
    }
}

// ── read LRU cache ────────────────────────────────────────────────────────────

bool CachingFragmentStore::rcExpired(const ReadEntry& e) const {
    if (cfg_.readCacheTtlMs <= 0) return false;
    auto age = std::chrono::steady_clock::now() - e.insertedAt;
    return age > std::chrono::milliseconds(cfg_.readCacheTtlMs);
}

void CachingFragmentStore::rcPut(const std::string& key, std::vector<uint8_t> data) {
    std::lock_guard<std::mutex> lk(rcMutex_);
    auto it = rcMap_.find(key);
    if (it != rcMap_.end()) {
        // Update existing entry
        rcBytes_ -= static_cast<int64_t>(it->second.second.data.size());
        rcOrder_.erase(it->second.first);
        rcMap_.erase(it);
    }
    rcOrder_.push_front(key);
    ReadEntry re;
    re.data = std::move(data);
    re.insertedAt = std::chrono::steady_clock::now();
    rcBytes_ += static_cast<int64_t>(re.data.size());
    rcMap_[key] = {rcOrder_.begin(), std::move(re)};
    rcEvict();
}

void CachingFragmentStore::rcGet(const std::string& key,
                                  std::vector<uint8_t>& out, bool& hit) {
    std::lock_guard<std::mutex> lk(rcMutex_);
    auto it = rcMap_.find(key);
    if (it == rcMap_.end()) { hit = false; return; }
    if (rcExpired(it->second.second)) {
        // Evict expired entry
        rcBytes_ -= static_cast<int64_t>(it->second.second.data.size());
        rcOrder_.erase(it->second.first);
        rcMap_.erase(it);
        hit = false;
        return;
    }
    // Move to front (most recently used)
    rcOrder_.erase(it->second.first);
    rcOrder_.push_front(key);
    it->second.first = rcOrder_.begin();
    out = it->second.second.data;
    hit = true;
}

void CachingFragmentStore::rcRemove(const std::string& key) {
    std::lock_guard<std::mutex> lk(rcMutex_);
    auto it = rcMap_.find(key);
    if (it != rcMap_.end()) {
        rcBytes_ -= static_cast<int64_t>(it->second.second.data.size());
        rcOrder_.erase(it->second.first);
        rcMap_.erase(it);
    }
}

void CachingFragmentStore::rcEvict() {
    // Called with rcMutex_ held
    while (!rcMap_.empty() &&
           (rcBytes_ > cfg_.readCacheMaxBytes ||
            static_cast<int>(rcMap_.size()) > cfg_.readCacheMaxEntries)) {
        // Evict least recently used (back of list)
        const std::string& lruKey = rcOrder_.back();
        auto it = rcMap_.find(lruKey);
        if (it != rcMap_.end()) {
            rcBytes_ -= static_cast<int64_t>(it->second.second.data.size());
            rcMap_.erase(it);
        }
        rcOrder_.pop_back();
    }
}

} // namespace mdb
