#pragma once
#include "tx_manager.h"
#include "fragment_store.h"
#include <string>
#include <thread>
#include <vector>
#include <map>
#include <mutex>
#include <atomic>
#include <memory>

namespace mdb {

/**
 * TCP coordination server for the distributed MDB protocol.
 * Runs on coordPort (usually tcpPort+1) and accepts connections from Java remote nodes.
 *
 * Implements:
 *   CMD_NODE_READY(26)      → CMD_SYNC_SNAPSHOT(27) with current snapshot name
 *   CMD_PUSH_DELTA(20)      → apply fragment delta → CMD_COMMIT_DISTRIBUTED(21)
 *   CMD_HEARTBEAT(28)       → heartbeat echo response
 *   CMD_PREPARE_TX(22)      → 2PC prepare: validate & lock tx snapshot
 *   CMD_COMMIT_PREPARED(23) → 2PC commit: merge prepared tx into target
 *   CMD_ABORT_PREPARED(24)  → 2PC abort: rollback prepared tx
 *   CMD_VACUUM_NOTIFY(25)   → vacuum notification (log only)
 *   CMD_SYNC_NOTIFY(29)     → broadcast sync notification to all connected remotes
 */
class DistributedServer {
public:
    DistributedServer(std::string basePath, int coordPort,
                      std::shared_ptr<FragmentStore> store);
    ~DistributedServer();

    /** Bind socket and spawn acceptor thread. Returns 0 on success. */
    int start();
    /** Stop and join all threads. */
    void stop();

    int boundPort() const { return boundPort_; }
    bool isRunning() const { return running_.load(); }

private:
    std::string basePath_;
    int coordPort_;
    std::shared_ptr<FragmentStore> store_;
    TxManager txManager_;

    std::atomic<bool> running_{false};
    int serverFd_ = -1;
    int boundPort_ = 0;
    std::thread acceptThread_;

    // Tracks connected client file descriptors for CMD_SYNC_NOTIFY broadcast
    std::mutex clientFdsMu_;
    std::vector<int> clientFds_;

    // Tracks prepared (not yet committed) transactions: txSnapshot -> targetSnapshot
    std::mutex preparedMu_;
    std::map<std::string, std::string> preparedTx_;

    void acceptLoop();
    void handleClient(int fd);

    // Protocol helpers
    static bool writeFrame(int fd, int cmd, const std::string& json);
    static bool readFrame(int fd, int& cmd, std::string& json);
    static bool readAll(int fd, void* buf, size_t n);
    static bool writeAll(int fd, const void* buf, size_t n);
    static int32_t readBE32(const uint8_t* p);
    static void writeBE32(uint8_t* p, int32_t v);
    static std::string jsonString(const std::string& json, const std::string& key);

    // Delta ingestion
    bool applyDelta(int fd, const std::string& nodeId, const std::string& targetSnapshot,
                    std::string& outMergedSnapshot, long& outConflictId, std::string& outError);
};

} // namespace mdb
