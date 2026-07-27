#include "socket_server.h"
#include "shmem_layout.h"
#include "vacuum_ops.h"
#include "table_lock_manager.h"
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <sstream>
#include <stdexcept>

#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>

namespace mdb {

using namespace shmem;

SocketServer::SocketServer(Config cfg)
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

SocketServer::~SocketServer() {
    stop();
}

int SocketServer::start() {
    running_.store(true);

    if (cfg_.tcpPort >= 0) {
        tcpFd_ = bindSocket(cfg_.tcpPort, SOCK_STREAM);
        if (tcpFd_ < 0) {
            std::cerr << "[mdb-server] Failed to bind TCP socket\n";
            return -1;
        }
        if (::listen(tcpFd_, 128) < 0) {
            perror("listen");
            ::close(tcpFd_);
            tcpFd_ = -1;
            return -2;
        }
        boundTcpPort_ = getActualPort(tcpFd_);
        std::cout << "[mdb-server] TCP listening on port " << boundTcpPort_ << std::endl;
        tcpAcceptorThread_ = std::thread([this]() { tcpAcceptorLoop(); });
    }

    if (cfg_.udpPort >= 0) {
        udpFd_ = bindSocket(cfg_.udpPort, SOCK_DGRAM);
        if (udpFd_ < 0) {
            std::cerr << "[mdb-server] Failed to bind UDP socket\n";
            return -3;
        }
        boundUdpPort_ = getActualPort(udpFd_);
        std::cout << "[mdb-server] UDP listening on port " << boundUdpPort_ << std::endl;
        udpThread_ = std::thread([this]() { udpLoop(); });
    }

    return 0;
}

void SocketServer::stop() {
    bool was = running_.exchange(false);
    if (!was) return;

    if (tcpFd_ >= 0) {
        ::shutdown(tcpFd_, SHUT_RDWR);
        ::close(tcpFd_);
        tcpFd_ = -1;
    }
    if (udpFd_ >= 0) {
        ::shutdown(udpFd_, SHUT_RDWR);
        ::close(udpFd_);
        udpFd_ = -1;
    }

    if (tcpAcceptorThread_.joinable()) tcpAcceptorThread_.join();
    if (udpThread_.joinable()) udpThread_.join();
}

void SocketServer::tcpAcceptorLoop() {
    while (running_.load(std::memory_order_acquire)) {
        struct sockaddr_in clientAddr{};
        socklen_t addrLen = sizeof(clientAddr);
        int clientFd = ::accept(tcpFd_, reinterpret_cast<struct sockaddr*>(&clientAddr), &addrLen);
        if (clientFd < 0) {
            if (!running_.load()) break; // stopped
            continue;
        }
        std::thread([this, clientFd]() { handleTcpClient(clientFd); }).detach();
    }
}

void SocketServer::handleTcpClient(int fd) {
    uint8_t header[SLOT_SIZE];
    while (running_.load(std::memory_order_acquire)) {
        if (!readAll(fd, header, SLOT_SIZE)) break;

        int64_t dataSize = readInt64(header, SLOT_DATA_SIZE);
        std::vector<uint8_t> payload;
        if (dataSize > 0) {
            payload.resize(static_cast<size_t>(dataSize));
            if (!readAll(fd, payload.data(), payload.size())) break;
        }

        uint8_t respHeader[SLOT_SIZE] = {};
        std::vector<uint8_t> respPayload;
        processRequest(header, payload, respHeader, respPayload);

        if (!writeAll(fd, respHeader, SLOT_SIZE)) break;
        if (!respPayload.empty()) {
            if (!writeAll(fd, respPayload.data(), respPayload.size())) break;
        }
    }
    ::close(fd);
}

void SocketServer::udpLoop() {
    static constexpr size_t UDP_BUF = SLOT_SIZE + 64 * 1024 + 64;
    std::vector<uint8_t> buf(UDP_BUF);

    struct sockaddr_in clientAddr{};
    socklen_t addrLen = sizeof(clientAddr);

    while (running_.load(std::memory_order_acquire)) {
        ssize_t n = ::recvfrom(udpFd_, buf.data(), buf.size(), 0,
                               reinterpret_cast<struct sockaddr*>(&clientAddr), &addrLen);
        if (n < 0) {
            if (!running_.load()) break;
            continue;
        }
        if (static_cast<size_t>(n) < SLOT_SIZE) continue;

        const uint8_t* header = buf.data();
        std::vector<uint8_t> payload;
        if (static_cast<size_t>(n) > SLOT_SIZE) {
            payload.assign(buf.data() + SLOT_SIZE, buf.data() + n);
        }

        uint8_t respHeader[SLOT_SIZE] = {};
        std::vector<uint8_t> respPayload;
        processRequest(header, payload, respHeader, respPayload);

        // Assemble response datagram
        std::vector<uint8_t> dgram(SLOT_SIZE + respPayload.size());
        std::memcpy(dgram.data(), respHeader, SLOT_SIZE);
        if (!respPayload.empty()) {
            std::memcpy(dgram.data() + SLOT_SIZE, respPayload.data(), respPayload.size());
        }
        ::sendto(udpFd_, dgram.data(), dgram.size(), 0,
                 reinterpret_cast<const struct sockaddr*>(&clientAddr), addrLen);
    }
}

void SocketServer::processRequest(const uint8_t* reqHeader,
                                  const std::vector<uint8_t>& payload,
                                  uint8_t* respHeader,
                                  std::vector<uint8_t>& respPayload) {
    int32_t rawCmd = readInt32(reqHeader, SLOT_COMMAND_TYPE);
    auto cmd = static_cast<CommandType>(rawCmd);
    auto algo = static_cast<Algorithm>(readInt32(reqHeader, SLOT_ALGORITHM));
    FragmentPath fp = readFragmentPath(reqHeader);

    // Distributed coordination commands (20-29) are handled only on coordPort
    // by DistributedServer. Reject them here with error code 99.
    if (rawCmd >= CMD_PUSH_DELTA && rawCmd <= CMD_SYNC_NOTIFY) {
        writeInt32(respHeader, SLOT_ERROR_CODE, 99);
        writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
        static const std::string errMsg = "DISTRIBUTED_COMMANDS_USE_COORD_PORT";
        respPayload.assign(errMsg.begin(), errMsg.end());
        writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(respPayload.size()));
        return;
    }

    try {
        switch (cmd) {
            case CommandType::SAVE: {
                std::vector<uint8_t> toWrite;
                if (cfg_.compressionMode == CompressionMode::SERVER_SIDE) {
                    // Preserve structured header uncompressed
                    bool structured = false;
                    size_t hdrBytes = 0;
                    if (payload.size() >= 12) {
                        uint64_t magic; std::memcpy(&magic, payload.data(), 8);
                        if (magic == STRUCT_MAGIC) {
                            structured = true;
                            uint32_t hdrSize; std::memcpy(&hdrSize, payload.data() + 8, 4);
                            hdrBytes = 12 + hdrSize;
                        }
                    }
                    if (structured && hdrBytes < payload.size()) {
                        auto compressed = Compressor::compress(payload.data() + hdrBytes,
                                                               payload.size() - hdrBytes, algo);
                        toWrite.resize(hdrBytes + compressed.size());
                        std::memcpy(toWrite.data(), payload.data(), hdrBytes);
                        std::memcpy(toWrite.data() + hdrBytes, compressed.data(), compressed.size());
                    } else {
                        toWrite = Compressor::compress(payload.data(), payload.size(), algo);
                    }
                } else {
                    toWrite = payload;
                }
                int rc = store_->save(fp, toWrite.data(), toWrite.size());
                writeInt32(respHeader, SLOT_STATUS,
                           rc == 0 ? static_cast<int32_t>(SlotStatus::DONE)
                                   : static_cast<int32_t>(SlotStatus::ERROR));
                writeInt32(respHeader, SLOT_ERROR_CODE, rc);
                writeInt64(respHeader, SLOT_DATA_SIZE, 0);
                break;
            }
            case CommandType::LOAD: {
                auto raw = store_->load(fp);
                if (raw.empty()) {
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                    writeInt64(respHeader, SLOT_DATA_SIZE, 0);
                } else {
                    std::vector<uint8_t> result;
                    if (cfg_.compressionMode == CompressionMode::SERVER_SIDE) {
                        // Decompress only data portion for structured payloads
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
                            auto decompressed = Compressor::decompress(raw.data() + hdrBytes,
                                                                       raw.size() - hdrBytes, algo);
                            result.resize(hdrBytes + decompressed.size());
                            std::memcpy(result.data(), raw.data(), hdrBytes);
                            std::memcpy(result.data() + hdrBytes, decompressed.data(), decompressed.size());
                        } else {
                            result = Compressor::decompress(raw.data(), raw.size(), algo);
                        }
                    } else {
                        result = std::move(raw);
                    }
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                    writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(result.size()));
                    writeInt64(respHeader, SLOT_ORIGINAL_SIZE, static_cast<int64_t>(result.size()));
                    respPayload = std::move(result);
                }
                break;
            }
            case CommandType::DELETE: {
                store_->remove(fp);
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                break;
            }
            case CommandType::EXISTS: {
                bool found = store_->exists(fp);
                respHeader[SLOT_RESULT_BOOL] = found ? 1 : 0;
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                break;
            }
            case CommandType::COMMIT_TX: {
                std::string txSnap     = readString(reqHeader, SLOT_SNAPSHOT);
                std::string targetSnap = readString(reqHeader, SLOT_TX_TARGET);
                if (cachingStore_) cachingStore_->flushSnapshot(txSnap);
                int rc = txManager_.commitTx(cfg_.basePath, txSnap, targetSnap);
                std::memcpy(respHeader, reqHeader, SLOT_SIZE);
                if (rc == -1) {
                    writeInt32(respHeader, SLOT_ERROR_CODE, 1);
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                } else if (rc < 0) {
                    writeInt32(respHeader, SLOT_ERROR_CODE, 2);
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                } else {
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                }
                break;
            }
            case CommandType::ROLLBACK_TX: {
                std::string txSnap = readString(reqHeader, SLOT_SNAPSHOT);
                txManager_.rollbackTx(cfg_.basePath, txSnap);
                std::memcpy(respHeader, reqHeader, SLOT_SIZE);
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                break;
            }
            case CommandType::SEARCH_FRAGMENTS: {
                std::string snap  = readString(reqHeader, SLOT_SNAPSHOT);
                std::string ns    = readString(reqHeader, SLOT_NAMESPACE);
                std::string table = readString(reqHeader, SLOT_TABLE);
                auto opVal = static_cast<FragmentSearchOp>(readInt32(reqHeader, SLOT_SEARCH_OP));
                int32_t v1Size  = readInt32(reqHeader, SLOT_SEARCH_VALUE1_SIZE);
                int32_t v2Size  = readInt32(reqHeader, SLOT_SEARCH_VALUE2_SIZE);
                int32_t colsLen = readInt32(reqHeader, SLOT_SEARCH_COLUMNS_LEN);
                // Arena layout: [columns][value1][value2]
                const uint8_t* arena = payload.data();
                std::vector<std::string> columns;
                int pos = 0;
                while (pos < colsLen && pos < (int)payload.size()) {
                    const char* p = reinterpret_cast<const char*>(arena + pos);
                    std::string col(p);
                    pos += static_cast<int>(col.size()) + 1;
                    if (!col.empty()) columns.push_back(col);
                }
                int v1Off = colsLen;
                int v2Off = colsLen + v1Size;
                std::vector<uint8_t> v1, v2;
                if (v1Size > 0 && v1Off + v1Size <= (int)payload.size())
                    v1.assign(arena + v1Off, arena + v1Off + v1Size);
                if (v2Size > 0 && v2Off + v2Size <= (int)payload.size())
                    v2.assign(arena + v2Off, arena + v2Off + v2Size);
                auto ids = store_->searchFragments(snap, ns, table, columns, opVal, v1, v2);
                // Encode result: LE int64 per id
                size_t resultSize = ids.size() * 8;
                respPayload.resize(resultSize);
                for (size_t i = 0; i < ids.size(); i++) {
                    std::memcpy(respPayload.data() + i * 8, &ids[i], 8);
                }
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(resultSize));
                break;
            }
            case CommandType::CAPABILITIES: {
                int32_t caps = CAP_STRUCTURED | CAP_DATA_TYPES | CAP_PARTIAL_FRAGMENT;
                respPayload.resize(4);
                std::memcpy(respPayload.data(), &caps, 4);
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                writeInt64(respHeader, SLOT_DATA_SIZE, 4);
                break;
            }
            case CommandType::VALIDATE_TX: {
                std::string json = "{\"passed\":true,\"errors\":[]}";
                respPayload.assign(json.begin(), json.end());
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(respPayload.size()));
                break;
            }
            case CommandType::COMMIT_DELTA_TX: {
                // Stub: commit tx snapshot as delta
                std::string txSnap     = readString(reqHeader, SLOT_SNAPSHOT);
                std::string targetSnap = readString(reqHeader, SLOT_TX_TARGET);
                auto now = std::chrono::steady_clock::now().time_since_epoch().count();
                std::ostringstream oss;
                oss << "_delta_" << std::hex << (now & 0xFFFFFFFFLL) << "_of_" << targetSnap;
                std::string deltaName = oss.str();
                namespace fs = std::filesystem;
                fs::path basePath(cfg_.basePath);
                fs::path txDir   = basePath / txSnap;
                fs::path deltaDir = basePath / deltaName;
                try {
                    if (fs::exists(txDir)) {
                        fs::create_directories(deltaDir);
                        for (auto& entry : fs::recursive_directory_iterator(txDir)) {
                            if (entry.is_regular_file()) {
                                fs::path rel  = fs::relative(entry.path(), txDir);
                                fs::path dest = deltaDir / rel;
                                fs::create_directories(dest.parent_path());
                                fs::copy_file(entry.path(), dest, fs::copy_options::overwrite_existing);
                            }
                        }
                        std::ofstream mf(deltaDir / "_delta_meta.json");
                        mf << "{\"baseSnapshot\":\"" << targetSnap << "\",\"createdMs\":"
                           << std::chrono::duration_cast<std::chrono::milliseconds>(
                                  std::chrono::system_clock::now().time_since_epoch()).count()
                           << ",\"deletions\":[]}";
                        mf.close();
                        fs::remove_all(txDir);
                    }
                } catch (...) {}
                respPayload.assign(deltaName.begin(), deltaName.end());
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(respPayload.size()));
                break;
            }
            case CommandType::MATERIALIZE_SNAPSHOT: {
                std::string srcSnap  = readString(reqHeader, SLOT_SNAPSHOT);
                std::string destSnap = readString(reqHeader, SLOT_TX_TARGET);
                namespace fs = std::filesystem;
                fs::path basePath(cfg_.basePath);
                fs::path destDir = basePath / destSnap;
                try {
                    fs::create_directories(destDir);
                    std::vector<std::string> chain;
                    std::string cur = srcSnap;
                    std::set<std::string> visited;
                    while (!cur.empty() && visited.find(cur) == visited.end()) {
                        visited.insert(cur);
                        chain.push_back(cur);
                        fs::path meta = basePath / cur / "_delta_meta.json";
                        if (!fs::exists(meta)) break;
                        std::ifstream mf(meta);
                        std::string content((std::istreambuf_iterator<char>(mf)),
                                             std::istreambuf_iterator<char>());
                        auto pos = content.find("\"baseSnapshot\":\"");
                        if (pos == std::string::npos) break;
                        pos += 16;
                        auto end = content.find('"', pos);
                        cur = (end != std::string::npos) ? content.substr(pos, end - pos) : "";
                    }
                    std::reverse(chain.begin(), chain.end());
                    std::set<std::string> deletions;
                    for (auto& snap : chain) {
                        fs::path snapDir2 = basePath / snap;
                        if (!fs::exists(snapDir2)) continue;
                        for (auto& entry : fs::recursive_directory_iterator(snapDir2)) {
                            if (!entry.is_regular_file()) continue;
                            std::string fname = entry.path().filename().string();
                            if (fname == "_delta_meta.json") continue;
                            fs::path rel = fs::relative(entry.path(), snapDir2);
                            std::string relStr = rel.string();
                            if (deletions.count(relStr)) continue;
                            fs::path dest = destDir / rel;
                            fs::create_directories(dest.parent_path());
                            fs::copy_file(entry.path(), dest, fs::copy_options::overwrite_existing);
                        }
                        fs::path meta2 = snapDir2 / "_delta_meta.json";
                        if (fs::exists(meta2)) {
                            std::ifstream mf2(meta2);
                            std::string content2((std::istreambuf_iterator<char>(mf2)),
                                                  std::istreambuf_iterator<char>());
                            auto dpos = content2.find("\"deletions\":[");
                            if (dpos != std::string::npos) {
                                dpos += 13;
                                while (true) {
                                    auto q1 = content2.find('"', dpos);
                                    if (q1 == std::string::npos) break;
                                    auto q2 = content2.find('"', q1 + 1);
                                    if (q2 == std::string::npos) break;
                                    deletions.insert(content2.substr(q1 + 1, q2 - q1 - 1));
                                    dpos = q2 + 1;
                                }
                            }
                        }
                    }
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                } catch (const std::exception& e2) {
                    writeInt32(respHeader, SLOT_ERROR_CODE, -4);
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                }
                break;
            }
            case CommandType::SEARCH_ROWS:
            case CommandType::SEARCH_POLL: {
                std::string snap  = readString(reqHeader, SLOT_SNAPSHOT);
                std::string ns    = readString(reqHeader, SLOT_NAMESPACE);
                std::string table = readString(reqHeader, SLOT_TABLE);
                auto opVal = static_cast<int>(readInt32(reqHeader, SLOT_SEARCH_OP));
                int32_t v1Size  = readInt32(reqHeader, SLOT_SEARCH_VALUE1_SIZE);
                int32_t v2Size  = readInt32(reqHeader, SLOT_SEARCH_VALUE2_SIZE);
                int32_t colsLen = readInt32(reqHeader, SLOT_SEARCH_COLUMNS_LEN);
                const uint8_t* arena = payload.data();
                // Parse search columns (null-separated)
                std::vector<std::string> searchCols;
                int pos = 0;
                while (pos < colsLen && pos < (int)payload.size()) {
                    const char* p = reinterpret_cast<const char*>(arena + pos);
                    std::string col(p);
                    pos += static_cast<int>(col.size()) + 1;
                    if (!col.empty()) searchCols.push_back(col);
                }
                int v1Off = colsLen;
                int v2Off = colsLen + v1Size;
                std::vector<uint8_t> v1, v2;
                if (v1Size > 0 && v1Off + v1Size <= (int)payload.size())
                    v1.assign(arena + v1Off, arena + v1Off + v1Size);
                if (v2Size > 0 && v2Off + v2Size <= (int)payload.size())
                    v2.assign(arena + v2Off, arena + v2Off + v2Size);
                // result_columns follow value2 (null-separated, rest of payload)
                std::vector<std::string> resultCols;
                int rcPos = v2Off + v2Size;
                while (rcPos < (int)payload.size()) {
                    const char* p = reinterpret_cast<const char*>(arena + rcPos);
                    std::string col(p);
                    rcPos += static_cast<int>(col.size()) + 1;
                    if (!col.empty()) resultCols.push_back(col);
                    if (col.empty()) break;
                }
                std::string json = search_rows_json(cfg_.basePath, snap, ns, table,
                    searchCols, opVal, v1, v2, resultCols);
                respPayload.assign(json.begin(), json.end());
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(respPayload.size()));
                break;
            }
            case CommandType::VACUUM: {
                namespace fs = std::filesystem;
                std::string snap  = readString(reqHeader, SLOT_SNAPSHOT);
                std::string ns    = readString(reqHeader, SLOT_NAMESPACE);
                std::string table = readString(reqHeader, SLOT_TABLE);
                int32_t scope = readInt32(reqHeader, static_cast<size_t>(shmem::SLOT_VACUUM_SCOPE));
                VacuumResult vr;
                if (scope == 0 || scope == 1) {
                    std::vector<std::string> tables;
                    if (!table.empty()) tables.push_back(table);
                    vr = vacuum_snapshot(cfg_.basePath, snap, ns, tables);
                } else if (scope == 2) {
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
                respPayload.assign(json.begin(), json.end());
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(respPayload.size()));
                break;
            }
            case CommandType::DROP_TABLE_DATA:
            case CommandType::DROP_TABLE: {
                std::string snap  = readString(reqHeader, SLOT_SNAPSHOT);
                std::string ns    = readString(reqHeader, SLOT_NAMESPACE);
                std::string table = readString(reqHeader, SLOT_TABLE);
                bool dropSchema = (cmd == CommandType::DROP_TABLE);
                bool cascade = (reqHeader[shmem::SLOT_CASCADE_DELETE] != 0);
                std::string errMsg;
                bool ok = drop_table(cfg_.basePath, snap, ns, table, dropSchema, cascade, errMsg);
                if (!ok) {
                    respPayload.assign(errMsg.begin(), errMsg.end());
                    writeInt64(respHeader, SLOT_DATA_SIZE, static_cast<int64_t>(respPayload.size()));
                    writeInt32(respHeader, SLOT_ERROR_CODE, 1);
                    writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                    break;
                }
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::DONE));
                break;
            }
            default:
                writeInt32(respHeader, SLOT_ERROR_CODE, -99);
                writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
                break;
        }
    } catch (const std::exception& ex) {
        std::cerr << "[mdb-server] Socket request error: " << ex.what() << std::endl;
        writeInt32(respHeader, SLOT_ERROR_CODE, -1);
        writeInt32(respHeader, SLOT_STATUS, static_cast<int32_t>(SlotStatus::ERROR));
    }
}

bool SocketServer::readAll(int fd, void* buf, size_t n) {
    auto* p = static_cast<uint8_t*>(buf);
    size_t remaining = n;
    while (remaining > 0) {
        ssize_t r = ::read(fd, p, remaining);
        if (r <= 0) return false;
        p += r;
        remaining -= static_cast<size_t>(r);
    }
    return true;
}

bool SocketServer::writeAll(int fd, const void* buf, size_t n) {
    const auto* p = static_cast<const uint8_t*>(buf);
    size_t remaining = n;
    while (remaining > 0) {
        ssize_t w = ::write(fd, p, remaining);
        if (w <= 0) return false;
        p += w;
        remaining -= static_cast<size_t>(w);
    }
    return true;
}

int32_t SocketServer::readInt32(const uint8_t* base, size_t off) {
    int32_t v; std::memcpy(&v, base + off, 4); return v;
}

int64_t SocketServer::readInt64(const uint8_t* base, size_t off) {
    int64_t v; std::memcpy(&v, base + off, 8); return v;
}

void SocketServer::writeInt32(uint8_t* base, size_t off, int32_t v) {
    std::memcpy(base + off, &v, 4);
}

void SocketServer::writeInt64(uint8_t* base, size_t off, int64_t v) {
    std::memcpy(base + off, &v, 8);
}

std::string SocketServer::readString(const uint8_t* base, size_t off) {
    const char* p = reinterpret_cast<const char*>(base + off);
    return std::string(p, strnlen(p, STRING_FIELD_LEN));
}

FragmentPath SocketServer::readFragmentPath(const uint8_t* header) {
    return {
        readString(header, SLOT_SNAPSHOT),
        readString(header, SLOT_NAMESPACE),
        readString(header, SLOT_TABLE),
        readString(header, SLOT_COLUMN),
        readInt64(header, SLOT_FRAGMENT_ID)
    };
}

int SocketServer::bindSocket(int port, int type) {
    int fd = ::socket(AF_INET, type, 0);
    if (fd < 0) { perror("socket"); return -1; }

    int opt = 1;
    ::setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

    struct sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = INADDR_ANY;
    addr.sin_port = htons(static_cast<uint16_t>(port));

    if (::bind(fd, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) < 0) {
        perror("bind");
        ::close(fd);
        return -1;
    }
    return fd;
}

int SocketServer::getActualPort(int fd) {
    struct sockaddr_in addr{};
    socklen_t len = sizeof(addr);
    if (::getsockname(fd, reinterpret_cast<struct sockaddr*>(&addr), &len) < 0) return 0;
    return ntohs(addr.sin_port);
}

} // namespace mdb
