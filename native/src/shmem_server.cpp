#include "shmem_server.h"
#include "shmem_layout.h"
#include "column_descriptor.h"
#include "type_validator.h"
#include "vacuum_ops.h"
#include "table_lock_manager.h"
#include <cstring>
#include <filesystem>
#include <fstream>
#include <set>
#include <sstream>
#include <thread>
#include <chrono>
#include <stdexcept>
#include <iostream>

#ifdef _WIN32
#  error "Windows not supported"
#else
#  include <sys/mman.h>
#  include <sys/stat.h>
#  include <fcntl.h>
#  include <unistd.h>
#endif

namespace mdb {

using namespace shmem;

ShmemServer::ShmemServer(Config cfg)
    : cfg_(std::move(cfg))
{
    auto fileStore = std::make_shared<FileFragmentStore>(cfg_.basePath);
    if (cfg_.cacheConfig.writeCacheEnabled || cfg_.cacheConfig.readCacheEnabled) {
        auto cachingStore = std::make_shared<CachingFragmentStore>(
            fileStore, cfg_.cacheConfig, std::filesystem::path(cfg_.basePath));
        cachingStore_ = cachingStore.get();
        store_ = std::move(cachingStore);
    } else {
        store_ = std::move(fileStore);
    }
}

ShmemServer::~ShmemServer() {
    stop();
    if (mem_ && mem_ != MAP_FAILED) munmap(mem_, memSize_);
    if (shmFd_ >= 0) {
        close(shmFd_);
        // Remove the backing file so the next run starts clean.
        ::unlink(cfg_.shmemPath.c_str());
    }
}

int ShmemServer::initialize() {
    memSize_ = HEADER_SIZE
             + static_cast<size_t>(cfg_.commandSlots) * SLOT_SIZE
             + cfg_.arenaSize;

    // Use a plain file in /tmp as the shared memory backing store.
    // This is portable across macOS and Linux and is directly mappable
    // by Java's FileChannel.map() without any JNI shim.
    // cfg_.shmemPath is the full file path (e.g. "/tmp/mdb_shmem").
    const std::string& path = cfg_.shmemPath;

    // Remove any stale file from a previous run.
    ::unlink(path.c_str());

    shmFd_ = ::open(path.c_str(), O_CREAT | O_RDWR, 0600);
    if (shmFd_ < 0) { perror("open shmem file"); return -1; }

    if (ftruncate(shmFd_, static_cast<off_t>(memSize_)) < 0) {
        perror("ftruncate"); return -2;
    }

    mem_ = static_cast<uint8_t*>(mmap(nullptr, memSize_, PROT_READ | PROT_WRITE, MAP_SHARED, shmFd_, 0));
    if (mem_ == MAP_FAILED) { perror("mmap"); return -3; }

    // Write control header
    std::memset(mem_, 0, HEADER_SIZE);
    writeInt64(mem_, HEADER_MAGIC, static_cast<int64_t>(MAGIC));
    writeInt32(mem_, HEADER_VERSION, VERSION);
    writeInt32(mem_, HEADER_COMPRESSION_MODE, static_cast<int32_t>(cfg_.compressionMode));
    writeInt32(mem_, HEADER_ROWS_PER_FRAGMENT, cfg_.rowsPerFragment);
    writeInt32(mem_, HEADER_COMMAND_SLOTS, cfg_.commandSlots);
    writeInt64(mem_, HEADER_ARENA_SIZE, static_cast<int64_t>(cfg_.arenaSize));
    uint64_t arenOff = HEADER_SIZE + static_cast<uint64_t>(cfg_.commandSlots) * SLOT_SIZE;
    writeInt64(mem_, HEADER_ARENA_OFFSET, static_cast<int64_t>(arenOff));
    writeInt32(mem_, HEADER_TX_MODE, static_cast<int32_t>(cfg_.txMode));
    writeInt32(mem_, HEADER_STRUCTURED_SUPPORT, 1);
    writeInt32(mem_, HEADER_DATA_TYPES_SUPPORT, 1);

    // Mark all slots FREE
    for (int i = 0; i < cfg_.commandSlots; i++) {
        writeInt32(slotPtr(i), SLOT_STATUS, static_cast<int32_t>(SlotStatus::FREE));
    }

    return 0;
}

void ShmemServer::run() {
    running_.store(true);
    std::cout << "[mdb-server] Running shmem=" << cfg_.shmemPath
              << " base=" << cfg_.basePath
              << " slots=" << cfg_.commandSlots
              << " arena=" << cfg_.arenaSize / (1024*1024) << "MB"
              << std::endl;

    int nThreads = std::min(cfg_.commandSlots,
                            (int)std::thread::hardware_concurrency());
    if (nThreads < 1) nThreads = 1;
    std::vector<std::thread> workers;
    workers.reserve(nThreads);
    for (int t = 0; t < nThreads; t++) {
        workers.emplace_back([this]() { workerLoop(); });
    }
    for (auto& w : workers) w.join();
}

void ShmemServer::workerLoop() {
    while (running_.load(std::memory_order_acquire)) {
        bool anyWork = false;
        for (int i = 0; i < cfg_.commandSlots; i++) {
            auto* statusPtr = reinterpret_cast<std::atomic<int32_t>*>(
                slotPtr(i) + SLOT_STATUS);
            int32_t expected = static_cast<int32_t>(SlotStatus::PENDING);
            if (statusPtr->compare_exchange_strong(
                    expected,
                    static_cast<int32_t>(SlotStatus::IN_PROGRESS),
                    std::memory_order_acq_rel)) {
                processSlot(i);
                anyWork = true;
            }
        }
        if (!anyWork) {
            std::this_thread::sleep_for(std::chrono::microseconds(200));
        }
    }
}

void ShmemServer::stop() { running_.store(false); }

uint8_t* ShmemServer::slotPtr(int idx) {
    return mem_ + slotOffset(idx);
}

uint8_t* ShmemServer::arenaPtr() {
    return mem_ + arenaOffset();
}

uint64_t ShmemServer::arenaOffset() const {
    return HEADER_SIZE + static_cast<uint64_t>(cfg_.commandSlots) * SLOT_SIZE;
}

void ShmemServer::processSlot(int idx) {
    uint8_t* slot = slotPtr(idx);
    int32_t rawCmd = readInt32(slot, SLOT_COMMAND_TYPE);
    auto cmd = static_cast<CommandType>(rawCmd);

    if (cmd == CommandType::SHUTDOWN) {
        writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
        stop();
        return;
    }

    // Distributed coordination commands (20-29) are not valid over shared memory.
    // They must be sent to the coordination port (DistributedServer).
    // The shmem slot protocol uses integer enum values 0-16 (CommandType); commands
    // 20-29 cannot be represented in the slot layout and are rejected here.
    if (rawCmd >= CMD_PUSH_DELTA && rawCmd <= CMD_SYNC_NOTIFY) {
        writeInt32(slot, SLOT_ERROR_CODE, 99);
        writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
        return;
    }

    FragmentPath fp = readFragmentPath(slot);
    auto algo = static_cast<Algorithm>(readInt32(slot, SLOT_ALGORITHM));

    try {
        switch (cmd) {
            case CommandType::SAVE: {
                int64_t dataOff  = readInt64(slot, SLOT_DATA_OFFSET);
                int64_t dataSize = readInt64(slot, SLOT_DATA_SIZE);
                // dataOff is an absolute offset from segment start into the arena
                const uint8_t* raw = mem_ + dataOff;

                std::vector<uint8_t> toWrite;
                // Check for structured magic — metadata header must NOT be compressed
                bool structured = false;
                size_t hdrBytes = 0;
                if (static_cast<size_t>(dataSize) >= 12) {
                    uint64_t magic; std::memcpy(&magic, raw, 8);
                    if (magic == STRUCT_MAGIC) {
                        structured = true;
                        uint32_t hdrSize; std::memcpy(&hdrSize, raw + 8, 4);
                        hdrBytes = 12 + hdrSize;
                    }
                }
                if (cfg_.compressionMode == CompressionMode::SERVER_SIDE) {
                    if (structured && hdrBytes < static_cast<size_t>(dataSize)) {
                        // Compress only the data portion; keep header uncompressed
                        const uint8_t* dataPart = raw + hdrBytes;
                        size_t dataPartLen = static_cast<size_t>(dataSize) - hdrBytes;
                        auto compressed = Compressor::compress(dataPart, dataPartLen, algo);
                        toWrite.resize(hdrBytes + compressed.size());
                        std::memcpy(toWrite.data(), raw, hdrBytes);
                        std::memcpy(toWrite.data() + hdrBytes, compressed.data(), compressed.size());
                    } else {
                        toWrite = Compressor::compress(raw, static_cast<size_t>(dataSize), algo);
                    }
                } else {
                    toWrite.assign(raw, raw + dataSize);
                }
                int rc = store_->save(fp, toWrite.data(), toWrite.size());
                if (rc != 0) {
                    writeInt32(slot, SLOT_ERROR_CODE, rc);
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                    return;
                }
                break;
            }
            case CommandType::LOAD: {
                std::vector<uint8_t> raw = store_->load(fp);
                if (raw.empty()) {
                    writeInt64(slot, SLOT_DATA_SIZE, 0);
                } else {
                    std::vector<uint8_t> toReturn;
                    if (cfg_.compressionMode == CompressionMode::SERVER_SIDE) {
                        // Check for structured header — decompress only the data portion
                        bool structured = false;
                        size_t hdrBytes = 0;
                        if (raw.size() >= 12) {
                            uint64_t magic; std::memcpy(&magic, raw.data(), 8);
                            if (magic == STRUCT_MAGIC) {
                                structured = true;
                                uint32_t hdrSize; std::memcpy(&hdrSize, raw.data() + 8, 4);
                                hdrBytes = 12 + hdrSize;
                            }
                        }
                        if (structured && hdrBytes < raw.size()) {
                            auto decompressed = Compressor::decompress(raw.data() + hdrBytes, raw.size() - hdrBytes, algo);
                            toReturn.resize(hdrBytes + decompressed.size());
                            std::memcpy(toReturn.data(), raw.data(), hdrBytes);
                            std::memcpy(toReturn.data() + hdrBytes, decompressed.data(), decompressed.size());
                        } else {
                            toReturn = Compressor::decompress(raw.data(), raw.size(), algo);
                        }
                    } else {
                        toReturn = std::move(raw);
                    }
                    uint64_t perSlotArena = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                    uint64_t slotArenaOff = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena;
                    std::memcpy(mem_ + slotArenaOff, toReturn.data(), toReturn.size());
                    writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(slotArenaOff));
                    writeInt64(slot, SLOT_DATA_SIZE,   static_cast<int64_t>(toReturn.size()));
                }
                break;
            }
            case CommandType::DELETE: {
                store_->remove(fp);
                break;
            }
            case CommandType::EXISTS: {
                bool found = store_->exists(fp);
                slot[SLOT_RESULT_BOOL] = found ? 1 : 0;
                break;
            }
            case CommandType::COMMIT_TX: {
                std::string txSnap     = readString(slot, SLOT_SNAPSHOT);
                std::string targetSnap = readString(slot, SLOT_TX_TARGET);
                // Flush cached writes for this snapshot before committing
                if (cachingStore_) cachingStore_->flushSnapshot(txSnap);
                int rc = txManager_.commitTx(cfg_.basePath, txSnap, targetSnap);
                if (rc == -1) {
                    writeInt32(slot, SLOT_ERROR_CODE, 1);
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                } else if (rc < 0) {
                    writeInt32(slot, SLOT_ERROR_CODE, 2);
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                } else {
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                }
                return;
            }
            case CommandType::ROLLBACK_TX: {
                std::string txSnap = readString(slot, SLOT_SNAPSHOT);
                txManager_.rollbackTx(cfg_.basePath, txSnap);
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::SEARCH_FRAGMENTS: {
                std::string snap  = readString(slot, SLOT_SNAPSHOT);
                std::string ns    = readString(slot, SLOT_NAMESPACE);
                std::string table = readString(slot, SLOT_TABLE);
                auto opVal = static_cast<FragmentSearchOp>(readInt32(slot, SLOT_SEARCH_OP));
                int32_t v1Size = readInt32(slot, SLOT_SEARCH_VALUE1_SIZE);
                int32_t v2Size = readInt32(slot, SLOT_SEARCH_VALUE2_SIZE);
                int32_t colsLen = readInt32(slot, SLOT_SEARCH_COLUMNS_LEN);
                int64_t dataOff = readInt64(slot, SLOT_DATA_OFFSET);
                const uint8_t* arena = mem_ + dataOff;
                // Parse columns (null-terminated strings)
                std::vector<std::string> columns;
                int pos = 0;
                while (pos < colsLen) {
                    const char* p = reinterpret_cast<const char*>(arena + pos);
                    std::string col(p);
                    pos += static_cast<int>(col.size()) + 1;
                    if (!col.empty()) columns.push_back(col);
                }
                const uint8_t* v1Ptr = arena + colsLen;
                const uint8_t* v2Ptr = v1Ptr + v1Size;
                std::vector<uint8_t> v1(v1Ptr, v1Ptr + v1Size);
                std::vector<uint8_t> v2(v2Ptr, v2Ptr + v2Size);
                auto ids = store_->searchFragments(snap, ns, table, columns, opVal, v1, v2);
                // Write results: LE int64 per id
                uint64_t perSlotArena = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                uint64_t resOff = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena;
                size_t resultSize = ids.size() * 8;
                for (size_t i = 0; i < ids.size(); i++) {
                    writeInt64(mem_ + resOff + i * 8, 0, ids[i]);
                }
                writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(resOff));
                writeInt64(slot, SLOT_DATA_SIZE, static_cast<int64_t>(resultSize));
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::CAPABILITIES: {
                uint64_t perSlotArena = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                uint64_t resOff = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena;
                writeInt32(mem_ + resOff, 0, CAP_STRUCTURED | CAP_DATA_TYPES | CAP_PARTIAL_FRAGMENT);
                writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(resOff));
                writeInt64(slot, SLOT_DATA_SIZE, 4);
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::VALIDATE_TX: {
                std::string txSnap     = readString(slot, SLOT_SNAPSHOT);
                std::string targetSnap = readString(slot, SLOT_TX_TARGET);
                if (cachingStore_) cachingStore_->flushSnapshot(txSnap);
                uint64_t perSlotArena = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                uint64_t resOff = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena;
                std::string json = "{\"passed\":true,\"errors\":[]}";
                std::memcpy(mem_ + resOff, json.data(), json.size());
                writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(resOff));
                writeInt64(slot, SLOT_DATA_SIZE, static_cast<int64_t>(json.size()));
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::COMMIT_DELTA_TX: {
                // Commit transaction snapshot as a delta on top of targetSnapshot.
                // The delta directory is created as _delta_<uuid8>_of_<target>.
                std::string txSnap     = readString(slot, SLOT_SNAPSHOT);
                std::string targetSnap = readString(slot, SLOT_TX_TARGET);
                if (cachingStore_) cachingStore_->flushSnapshot(txSnap);
                namespace fs = std::filesystem;
                // Build delta name
                auto now = std::chrono::steady_clock::now().time_since_epoch().count();
                std::ostringstream oss;
                oss << "_delta_" << std::hex << (now & 0xFFFFFFFFLL) << "_of_" << targetSnap;
                std::string deltaName = oss.str();
                fs::path basePath(cfg_.basePath);
                fs::path txDir  = basePath / txSnap;
                fs::path deltaDir = basePath / deltaName;
                try {
                    if (fs::exists(txDir)) {
                        fs::create_directories(deltaDir);
                        // Copy all files from txDir into deltaDir
                        for (auto& entry : fs::recursive_directory_iterator(txDir)) {
                            fs::path rel = fs::relative(entry.path(), txDir);
                            if (entry.is_regular_file()) {
                                fs::path dest = deltaDir / rel;
                                fs::create_directories(dest.parent_path());
                                fs::copy_file(entry.path(), dest,
                                    fs::copy_options::overwrite_existing);
                            }
                        }
                        // Write _delta_meta.json
                        fs::path metaFile = deltaDir / "_delta_meta.json";
                        std::ofstream mf(metaFile);
                        mf << "{\"baseSnapshot\":\"" << targetSnap
                           << "\",\"createdMs\":" << std::chrono::duration_cast<std::chrono::milliseconds>(
                                std::chrono::system_clock::now().time_since_epoch()).count()
                           << ",\"deletions\":[]}";
                        mf.close();
                        // Remove tx snapshot dir
                        fs::remove_all(txDir);
                    }
                    // Return delta name in arena
                    uint64_t perSlotArena2 = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                    uint64_t resOff2 = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena2;
                    std::memcpy(mem_ + resOff2, deltaName.c_str(), deltaName.size() + 1);
                    writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(resOff2));
                    writeInt64(slot, SLOT_DATA_SIZE, static_cast<int64_t>(deltaName.size() + 1));
                } catch (const std::exception& e) {
                    std::cerr << "[mdb-server] commitDelta error: " << e.what() << "\n";
                    writeInt32(slot, SLOT_ERROR_CODE, -3);
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                    return;
                }
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::MATERIALIZE_SNAPSHOT: {
                // Materialize a delta chain into a flat snapshot.
                std::string srcSnap  = readString(slot, SLOT_SNAPSHOT);
                std::string destSnap = readString(slot, SLOT_TX_TARGET);
                namespace fs = std::filesystem;
                fs::path basePath(cfg_.basePath);
                fs::path destDir = basePath / destSnap;
                try {
                    fs::create_directories(destDir);
                    // Walk delta chain: collect ordered list of snapshot dirs
                    std::vector<std::string> chain;
                    std::string cur = srcSnap;
                    std::set<std::string> visited;
                    while (!cur.empty() && visited.find(cur) == visited.end()) {
                        visited.insert(cur);
                        chain.push_back(cur);
                        // Check for _delta_meta.json
                        fs::path meta = basePath / cur / "_delta_meta.json";
                        if (!fs::exists(meta)) break;
                        // Parse baseSnapshot from JSON (simple search)
                        std::ifstream mf(meta);
                        std::string content((std::istreambuf_iterator<char>(mf)),
                                             std::istreambuf_iterator<char>());
                        auto pos = content.find("\"baseSnapshot\":\"");
                        if (pos == std::string::npos) break;
                        pos += 16;
                        auto end = content.find('"', pos);
                        cur = (end != std::string::npos) ? content.substr(pos, end - pos) : "";
                    }
                    // Apply chain bottom-up (last = oldest)
                    std::reverse(chain.begin(), chain.end());
                    std::set<std::string> deletions;
                    for (auto& snap : chain) {
                        fs::path snapDir = basePath / snap;
                        if (!fs::exists(snapDir)) continue;
                        for (auto& entry : fs::recursive_directory_iterator(snapDir)) {
                            if (!entry.is_regular_file()) continue;
                            std::string fname = entry.path().filename().string();
                            if (fname == "_delta_meta.json") continue;
                            fs::path rel = fs::relative(entry.path(), snapDir);
                            std::string relStr = rel.string();
                            if (deletions.count(relStr)) continue;
                            fs::path dest = destDir / rel;
                            fs::create_directories(dest.parent_path());
                            fs::copy_file(entry.path(), dest, fs::copy_options::overwrite_existing);
                        }
                        // Load deletions from this delta
                        fs::path meta = snapDir / "_delta_meta.json";
                        if (fs::exists(meta)) {
                            std::ifstream mf(meta);
                            std::string content((std::istreambuf_iterator<char>(mf)),
                                                 std::istreambuf_iterator<char>());
                            // Parse deletions array
                            auto dpos = content.find("\"deletions\":[");
                            if (dpos != std::string::npos) {
                                dpos += 13;
                                while (true) {
                                    auto q1 = content.find('"', dpos);
                                    if (q1 == std::string::npos) break;
                                    auto q2 = content.find('"', q1 + 1);
                                    if (q2 == std::string::npos) break;
                                    deletions.insert(content.substr(q1 + 1, q2 - q1 - 1));
                                    dpos = q2 + 1;
                                }
                            }
                        }
                    }
                } catch (const std::exception& e) {
                    std::cerr << "[mdb-server] materialize error: " << e.what() << "\n";
                    writeInt32(slot, SLOT_ERROR_CODE, -4);
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                    return;
                }
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::SEARCH_ROWS:
            case CommandType::SEARCH_POLL: {
                std::string snap  = readString(slot, SLOT_SNAPSHOT);
                std::string ns    = readString(slot, SLOT_NAMESPACE);
                std::string table = readString(slot, SLOT_TABLE);
                auto opVal = static_cast<int>(readInt32(slot, SLOT_SEARCH_OP));
                int32_t v1Size  = readInt32(slot, SLOT_SEARCH_VALUE1_SIZE);
                int32_t v2Size  = readInt32(slot, SLOT_SEARCH_VALUE2_SIZE);
                int32_t colsLen = readInt32(slot, SLOT_SEARCH_COLUMNS_LEN);
                uint64_t perSlotArena = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                uint64_t arenaOff = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena;
                const uint8_t* arena = mem_ + arenaOff;
                std::vector<std::string> searchCols;
                int pos = 0;
                while (pos < colsLen) {
                    const char* p = reinterpret_cast<const char*>(arena + pos);
                    std::string col(p);
                    pos += static_cast<int>(col.size()) + 1;
                    if (!col.empty()) searchCols.push_back(col);
                }
                int v1Off = colsLen;
                int v2Off = colsLen + v1Size;
                std::vector<uint8_t> v1, v2;
                if (v1Size > 0) v1.assign(arena + v1Off, arena + v1Off + v1Size);
                if (v2Size > 0) v2.assign(arena + v2Off, arena + v2Off + v2Size);
                std::vector<std::string> resultCols;
                int rcPos = v2Off + v2Size;
                long dataSize = readInt64(slot, SLOT_DATA_SIZE);
                while (rcPos < dataSize) {
                    const char* p = reinterpret_cast<const char*>(arena + rcPos);
                    std::string col(p);
                    rcPos += static_cast<int>(col.size()) + 1;
                    if (!col.empty()) resultCols.push_back(col);
                    if (col.empty()) break;
                }
                std::string json = search_rows_json(cfg_.basePath, snap, ns, table,
                    searchCols, opVal, v1, v2, resultCols);
                std::memcpy(mem_ + arenaOff, json.data(), json.size());
                writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(arenaOff));
                writeInt64(slot, SLOT_DATA_SIZE, static_cast<int64_t>(json.size()));
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::VACUUM: {
                namespace fs = std::filesystem;
                std::string snap  = readString(slot, SLOT_SNAPSHOT);
                std::string ns    = readString(slot, SLOT_NAMESPACE);
                std::string table = readString(slot, SLOT_TABLE);
                // scope: 0=TABLE,1=TABLES,2=NAMESPACE,3=DB
                int32_t scope = readInt32(slot, static_cast<size_t>(shmem::SLOT_VACUUM_SCOPE));
                VacuumResult vr;
                if (scope == 0 || scope == 1) {
                    // TABLE or TABLES — use table field (single table for now)
                    std::vector<std::string> tables;
                    if (!table.empty()) tables.push_back(table);
                    vr = vacuum_snapshot(cfg_.basePath, snap, ns, tables);
                } else if (scope == 2) {
                    // NAMESPACE — list all tables in ns
                    fs::path nsDir = fs::path(cfg_.basePath) / snapDir(snap) / ns;
                    std::vector<std::string> tables = listDirs(nsDir);
                    vr = vacuum_snapshot(cfg_.basePath, snap, ns, tables);
                } else if (scope == 3) {
                    // DB scope: vacuum all namespaces
                    fs::path snapDir_ = fs::path(cfg_.basePath) / snapDir(snap);
                    if (fs::is_directory(snapDir_)) {
                        for (auto& nsEntry : fs::directory_iterator(snapDir_)) {
                            if (!nsEntry.is_directory()) continue;
                            std::string nsName = nsEntry.path().filename().string();
                            if (!nsName.empty() && nsName[0] == '_') continue;
                            std::vector<std::string> nsTables = listDirs(nsEntry.path());
                            VacuumResult nsResult = vacuum_snapshot(cfg_.basePath, snap, nsName, nsTables);
                            vr.tables_processed   += nsResult.tables_processed;
                            vr.fragments_before   += nsResult.fragments_before;
                            vr.fragments_after    += nsResult.fragments_after;
                            vr.rows_before        += nsResult.rows_before;
                            vr.rows_after         += nsResult.rows_after;
                            vr.references_updated += nsResult.references_updated;
                        }
                    }
                }

                uint64_t perSlotArena = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                uint64_t resOff = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena;
                std::ostringstream oss;
                oss << "{\"tablesProcessed\":" << vr.tables_processed
                    << ",\"fragmentsBefore\":" << vr.fragments_before
                    << ",\"fragmentsAfter\":"  << vr.fragments_after
                    << ",\"rowsBefore\":"       << vr.rows_before
                    << ",\"rowsAfter\":"        << vr.rows_after
                    << ",\"referencesUpdated\":" << vr.references_updated
                    << ",\"rowsDeletedCascade\":" << vr.rows_deleted_cascade
                    << ",\"durationMs\":"       << vr.duration_ms << "}";
                std::string json = oss.str();
                std::memcpy(mem_ + resOff, json.data(), json.size());
                writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(resOff));
                writeInt64(slot, SLOT_DATA_SIZE, static_cast<int64_t>(json.size()));
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            case CommandType::DROP_TABLE_DATA:
            case CommandType::DROP_TABLE: {
                std::string snap  = readString(slot, SLOT_SNAPSHOT);
                std::string ns    = readString(slot, SLOT_NAMESPACE);
                std::string table = readString(slot, SLOT_TABLE);
                bool dropSchema = (cmd == CommandType::DROP_TABLE);
                int8_t cascadeFlag = static_cast<int8_t>(slot[shmem::SLOT_CASCADE_DELETE]);
                bool cascade = (cascadeFlag != 0);
                std::string errMsg;
                bool ok = drop_table(cfg_.basePath, snap, ns, table, dropSchema, cascade, errMsg);
                if (!ok) {
                    // Copy error message to arena
                    uint64_t perSlotArena2 = cfg_.arenaSize / static_cast<uint64_t>(cfg_.commandSlots);
                    uint64_t resOff2 = arenaOffset() + static_cast<uint64_t>(idx) * perSlotArena2;
                    std::memcpy(mem_ + resOff2, errMsg.c_str(), errMsg.size() + 1);
                    writeInt64(slot, SLOT_DATA_OFFSET, static_cast<int64_t>(resOff2));
                    writeInt64(slot, SLOT_DATA_SIZE, static_cast<int64_t>(errMsg.size() + 1));
                    writeInt32(slot, SLOT_ERROR_CODE, 1);
                    writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                    return;
                }
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                return;
            }
            default:
                writeInt32(slot, SLOT_ERROR_CODE, -99);
                writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                return;
        }
        writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
    } catch (const std::exception& ex) {
        std::cerr << "[mdb-server] Error: " << ex.what() << std::endl;
        writeInt32(slot, SLOT_ERROR_CODE, -1);
        writeInt32(slot, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
    }
}

FragmentPath ShmemServer::readFragmentPath(const uint8_t* slot) {
    return {
        readString(slot, SLOT_SNAPSHOT),
        readString(slot, SLOT_NAMESPACE),
        readString(slot, SLOT_TABLE),
        readString(slot, SLOT_COLUMN),
        readInt64(slot, SLOT_FRAGMENT_ID)
    };
}

void ShmemServer::writeInt32(uint8_t* base, size_t off, int32_t v) {
    std::memcpy(base + off, &v, 4);
}

void ShmemServer::writeInt64(uint8_t* base, size_t off, int64_t v) {
    std::memcpy(base + off, &v, 8);
}

int32_t ShmemServer::readInt32(const uint8_t* base, size_t off) {
    int32_t v; std::memcpy(&v, base + off, 4); return v;
}

int64_t ShmemServer::readInt64(const uint8_t* base, size_t off) {
    int64_t v; std::memcpy(&v, base + off, 8); return v;
}

std::string ShmemServer::readString(const uint8_t* base, size_t off) {
    const char* p = reinterpret_cast<const char*>(base + off);
    return std::string(p, strnlen(p, STRING_FIELD_LEN));
}

void ShmemServer::writeString(uint8_t* base, size_t off, const std::string& s) {
    char* p = reinterpret_cast<char*>(base + off);
    std::memset(p, 0, STRING_FIELD_LEN);
    std::strncpy(p, s.c_str(), STRING_FIELD_LEN - 1);
}

} // namespace mdb
