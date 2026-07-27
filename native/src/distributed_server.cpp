#include "distributed_server.h"
#include "fragment_flags.h"
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <iostream>
#include <cstring>
#include <chrono>

namespace mdb {
namespace fs = std::filesystem;

// Distributed command constants — sourced from mdb_types.h (same namespace).
// CMD_HEARTBEAT aliases CMD_HEARTBEAT_DIST (value 28) for local readability.
static constexpr int CMD_HEARTBEAT = CMD_HEARTBEAT_DIST;

// Temporary namespace constant (must match Java TemporaryNamespace.NAME)
static constexpr const char* TEMP_NAMESPACE = "_temp";

DistributedServer::DistributedServer(std::string basePath, int coordPort,
                                     std::shared_ptr<FragmentStore> store)
    : basePath_(std::move(basePath)), coordPort_(coordPort), store_(std::move(store)) {}

DistributedServer::~DistributedServer() { stop(); }

int DistributedServer::start() {
    serverFd_ = ::socket(AF_INET, SOCK_STREAM, 0);
    if (serverFd_ < 0) return -1;
    int opt = 1;
    ::setsockopt(serverFd_, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));
    struct sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = INADDR_ANY;
    addr.sin_port = htons(static_cast<uint16_t>(coordPort_));
    if (::bind(serverFd_, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) < 0) {
        ::close(serverFd_); serverFd_ = -1; return -2;
    }
    if (::listen(serverFd_, 32) < 0) {
        ::close(serverFd_); serverFd_ = -1; return -3;
    }
    struct sockaddr_in actual{};
    socklen_t len = sizeof(actual);
    ::getsockname(serverFd_, reinterpret_cast<struct sockaddr*>(&actual), &len);
    boundPort_ = ntohs(actual.sin_port);
    running_.store(true);
    acceptThread_ = std::thread([this]{ acceptLoop(); });
    std::cout << "[DistributedServer] Listening on coordPort " << boundPort_ << std::endl;
    return 0;
}

void DistributedServer::stop() {
    bool was = running_.exchange(false);
    if (!was) return;
    if (serverFd_ >= 0) { ::shutdown(serverFd_, SHUT_RDWR); ::close(serverFd_); serverFd_ = -1; }
    if (acceptThread_.joinable()) acceptThread_.join();
}

void DistributedServer::acceptLoop() {
    while (running_.load()) {
        int fd = ::accept(serverFd_, nullptr, nullptr);
        if (fd < 0) { if (!running_.load()) break; continue; }
        std::thread t([this, fd]{
            handleClient(fd);
            ::close(fd);
        });
        t.detach();
    }
}

void DistributedServer::handleClient(int fd) {
    // Register this client for CMD_SYNC_NOTIFY broadcast
    {
        std::lock_guard<std::mutex> lk(clientFdsMu_);
        clientFds_.push_back(fd);
    }

    while (true) {
        int cmd; std::string json;
        if (!readFrame(fd, cmd, json)) break;

        if (cmd == CMD_NODE_READY) {
            // Respond with current snapshot name
            writeFrame(fd, CMD_SYNC_SNAPSHOT, R"({"currentSnapshot":"_live"})");

        } else if (cmd == CMD_PUSH_DELTA) {
            std::string nodeId   = jsonString(json, "nodeId");
            std::string target   = jsonString(json, "targetSnapshot");
            if (target.empty()) target = "_live";

            std::string mergedSnapshot; long conflictId = -1; std::string errMsg;
            bool ok = applyDelta(fd, nodeId, target, mergedSnapshot, conflictId, errMsg);

            std::ostringstream resp;
            if (ok) {
                resp << R"({"success":true,"mergedSnapshotName":")" << mergedSnapshot << R"("})";
            } else if (conflictId >= 0) {
                resp << R"({"success":false,"conflictFragmentId":)" << conflictId
                     << R"(,"errorMessage":"conflict"})";
            } else {
                resp << R"({"success":false,"conflictFragmentId":-1,"errorMessage":")"
                     << errMsg << R"("})";
            }
            writeFrame(fd, CMD_COMMIT_DISTRIBUTED, resp.str());

        } else if (cmd == CMD_HEARTBEAT) {
            writeFrame(fd, CMD_HEARTBEAT, "{}");

        } else if (cmd == CMD_PREPARE_TX) {
            // 2PC prepare: validate tx snapshot, record intent without merging
            std::string txSnap     = jsonString(json, "txSnapshot");
            std::string targetSnap = jsonString(json, "targetSnapshot");
            if (targetSnap.empty()) targetSnap = "_live";

            if (txSnap.empty()) {
                writeFrame(fd, CMD_PREPARE_TX, R"({"prepared":false,"reason":"missing txSnapshot"})");
            } else {
                // Check: tx directory exists (basic validation)
                fs::path txDir = fs::path(basePath_) / txSnap;
                bool exists = fs::exists(txDir) && fs::is_directory(txDir);
                if (!exists) {
                    writeFrame(fd, CMD_PREPARE_TX, R"({"prepared":false,"reason":"txSnapshot not found"})");
                } else {
                    // Check for conflicts via listTxFragments — look for conflicting fragment
                    // existence in the target snapshot. We simply record the intent here.
                    std::lock_guard<std::mutex> lk(preparedMu_);
                    if (preparedTx_.count(txSnap)) {
                        writeFrame(fd, CMD_PREPARE_TX, R"({"prepared":false,"reason":"already prepared"})");
                    } else {
                        preparedTx_[txSnap] = targetSnap;
                        writeFrame(fd, CMD_PREPARE_TX, R"({"prepared":true})");
                    }
                }
            }

        } else if (cmd == CMD_COMMIT_PREPARED) {
            // 2PC commit: merge the previously prepared tx snapshot
            std::string txSnap = jsonString(json, "txSnapshot");
            std::string targetSnap;
            {
                std::lock_guard<std::mutex> lk(preparedMu_);
                auto it = preparedTx_.find(txSnap);
                if (it == preparedTx_.end()) {
                    writeFrame(fd, CMD_COMMIT_PREPARED, R"({"committed":false,"reason":"not prepared"})");
                    continue;
                }
                targetSnap = it->second;
            }

            int rc = txManager_.commitTx(basePath_, txSnap, targetSnap);
            if (rc == 0) {
                std::lock_guard<std::mutex> lk(preparedMu_);
                preparedTx_.erase(txSnap);
                writeFrame(fd, CMD_COMMIT_PREPARED, R"({"committed":true})");
            } else {
                std::lock_guard<std::mutex> lk(preparedMu_);
                preparedTx_.erase(txSnap);
                std::string reason = (rc == -1) ? "conflict" : ("commit error " + std::to_string(rc));
                writeFrame(fd, CMD_COMMIT_PREPARED,
                           "{\"committed\":false,\"reason\":\"" + reason + "\"}");
            }

        } else if (cmd == CMD_ABORT_PREPARED) {
            // 2PC abort: rollback the prepared tx
            std::string txSnap = jsonString(json, "txSnapshot");
            txManager_.rollbackTx(basePath_, txSnap);
            {
                std::lock_guard<std::mutex> lk(preparedMu_);
                preparedTx_.erase(txSnap);
            }
            writeFrame(fd, CMD_ABORT_PREPARED, R"({"aborted":true})");

        } else if (cmd == CMD_VACUUM_NOTIFY) {
            // Notification that a vacuum has run on a remote; log and no-op
            std::string snapshot = jsonString(json, "snapshot");
            std::string ns       = jsonString(json, "ns");
            std::string table    = jsonString(json, "table");
            std::cout << "[DistributedServer] VACUUM_NOTIFY snapshot=" << snapshot
                      << " ns=" << ns << " table=" << table << std::endl;
            writeFrame(fd, CMD_VACUUM_NOTIFY, "{}");

        } else if (cmd == CMD_SYNC_NOTIFY) {
            // Broadcast to all other connected remotes
            std::vector<int> others;
            {
                std::lock_guard<std::mutex> lk(clientFdsMu_);
                for (int cfd : clientFds_) {
                    if (cfd != fd) others.push_back(cfd);
                }
            }
            for (int cfd : others) {
                writeFrame(cfd, CMD_SYNC_NOTIFY, json);
            }
            writeFrame(fd, CMD_SYNC_NOTIFY, "{}");
        }
    }

    // Unregister this client
    {
        std::lock_guard<std::mutex> lk(clientFdsMu_);
        auto it = std::find(clientFds_.begin(), clientFds_.end(), fd);
        if (it != clientFds_.end()) clientFds_.erase(it);
    }
}

bool DistributedServer::applyDelta(int fd, const std::string& /*nodeId*/,
                                   const std::string& targetSnapshot,
                                   std::string& outMerged, long& outConflictId,
                                   std::string& outError) {
    // Read fragment count
    uint8_t buf4[4];
    if (!readAll(fd, buf4, 4)) { outError = "read error"; return false; }
    int32_t count = readBE32(buf4);

    // Generate tx snapshot name using timestamp
    auto now = std::chrono::steady_clock::now().time_since_epoch().count();
    std::string txSnapshot = "_dist_tx_" + std::to_string(::getpid())
                           + "_" + std::to_string(now);

    fs::path txDir = fs::path(basePath_) / txSnapshot;
    fs::create_directories(txDir);

    for (int i = 0; i < count; i++) {
        // Read metadata JSON
        if (!readAll(fd, buf4, 4)) { fs::remove_all(txDir); outError = "meta len read error"; return false; }
        int32_t metaLen = readBE32(buf4);
        if (metaLen < 0 || metaLen > 1024*1024) { fs::remove_all(txDir); outError = "meta too large"; return false; }
        std::string meta(metaLen, '\0');
        if (metaLen > 0 && !readAll(fd, meta.data(), metaLen)) {
            fs::remove_all(txDir); outError = "meta read error"; return false;
        }

        // Parse metadata fields
        std::string ns    = jsonString(meta, "ns");
        std::string table = jsonString(meta, "table");
        std::string col   = jsonString(meta, "col");
        bool sfrag = meta.find("\"sfrag\":true") != std::string::npos;

        // Extract fragment id (numeric)
        long fragId = 0;
        auto p = meta.find("\"id\":");
        if (p != std::string::npos) {
            try { fragId = std::stol(meta.substr(p + 5)); } catch (...) {}
        }

        // Read fragment data
        if (!readAll(fd, buf4, 4)) { fs::remove_all(txDir); outError = "data len read error"; return false; }
        int32_t dataLen = readBE32(buf4);
        if (dataLen < 0 || dataLen > 256*1024*1024) { fs::remove_all(txDir); outError = "data too large"; return false; }
        std::vector<uint8_t> data(dataLen);
        if (dataLen > 0 && !readAll(fd, data.data(), dataLen)) {
            fs::remove_all(txDir); outError = "data read error"; return false;
        }

        // Skip _temp namespace fragments — never commit to live
        if (ns == TEMP_NAMESPACE) continue;

        // Write fragment to tx snapshot: txDir/ns/table/col/fragId.{frag|sfrag|pfrag}
        fs::path fragDir = txDir / ns / table / col;
        fs::create_directories(fragDir);
        bool partial = isPartialFragment(data.data(), data.size());
        std::string ext = partial ? ".pfrag" : (sfrag ? ".sfrag" : ".frag");
        fs::path fragPath = fragDir / (std::to_string(fragId) + ext);
        std::ofstream out(fragPath, std::ios::binary);
        if (!out) { fs::remove_all(txDir); outError = "write error"; return false; }
        if (dataLen > 0) {
            out.write(reinterpret_cast<const char*>(data.data()), data.size());
        }
    }

    // Commit the tx snapshot via TxManager
    int rc = txManager_.commitTx(basePath_, txSnapshot, targetSnapshot);
    if (rc == -1) { outConflictId = 0; outError = "conflict"; return false; }
    if (rc < 0)   { outError = "commit error " + std::to_string(rc); return false; }

    outMerged = targetSnapshot.empty() ? "_live" : targetSnapshot;
    return true;
}

// ── wire helpers ──────────────────────────────────────────────────────────────

bool DistributedServer::writeFrame(int fd, int cmd, const std::string& json) {
    uint8_t hdr[8];
    writeBE32(hdr,   static_cast<int32_t>(cmd));
    writeBE32(hdr+4, static_cast<int32_t>(json.size()));
    return writeAll(fd, hdr, 8) && writeAll(fd, json.data(), json.size());
}

bool DistributedServer::readFrame(int fd, int& cmd, std::string& json) {
    uint8_t hdr[8];
    if (!readAll(fd, hdr, 8)) return false;
    cmd = static_cast<int>(readBE32(hdr));
    int32_t len = readBE32(hdr + 4);
    if (len < 0 || len > 4*1024*1024) return false; // sanity
    json.resize(len);
    return len == 0 || readAll(fd, json.data(), len);
}

bool DistributedServer::readAll(int fd, void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t r = ::recv(fd, static_cast<char*>(buf)+done, n-done, 0);
        if (r <= 0) return false;
        done += r;
    }
    return true;
}

bool DistributedServer::writeAll(int fd, const void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t w = ::send(fd, static_cast<const char*>(buf)+done, n-done, 0);
        if (w <= 0) return false;
        done += w;
    }
    return true;
}

int32_t DistributedServer::readBE32(const uint8_t* p) {
    return static_cast<int32_t>(
        (static_cast<uint32_t>(p[0])<<24) |
        (static_cast<uint32_t>(p[1])<<16) |
        (static_cast<uint32_t>(p[2])<<8)  |
        static_cast<uint32_t>(p[3]));
}

void DistributedServer::writeBE32(uint8_t* p, int32_t v) {
    auto u = static_cast<uint32_t>(v);
    p[0] = (u>>24)&0xFF; p[1] = (u>>16)&0xFF; p[2] = (u>>8)&0xFF; p[3] = u&0xFF;
}

std::string DistributedServer::jsonString(const std::string& json, const std::string& key) {
    std::string search = "\"" + key + "\":\"";
    auto idx = json.find(search);
    if (idx == std::string::npos) return "";
    size_t start = idx + search.size();
    size_t end = json.find('"', start);
    return end == std::string::npos ? "" : json.substr(start, end-start);
}

} // namespace mdb
