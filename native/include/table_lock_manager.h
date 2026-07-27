#pragma once
#include <map>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <vector>
#include <algorithm>

namespace mdb {

/**
 * Coarse per-(snapshot/namespace/table) read-write lock manager.
 *
 * Vacuum acquires write locks on all affected tables before any I/O.
 * Normal fragment operations may acquire read locks (shared, non-blocking between readers).
 *
 * Lock keys are sorted before acquisition to prevent deadlock when locking multiple tables.
 */
class TableLockManager {
    std::map<std::string, std::shared_mutex> locks_;
    std::mutex map_mutex_;

    std::shared_mutex& lockFor(const std::string& key) {
        std::lock_guard<std::mutex> g(map_mutex_);
        return locks_[key]; // creates if absent
    }

    static std::string makeKey(const std::string& snap, const std::string& ns, const std::string& tbl) {
        return snap + "/" + ns + "/" + tbl;
    }

public:
    void lock_write(const std::string& snap, const std::string& ns, const std::string& tbl) {
        lockFor(makeKey(snap, ns, tbl)).lock();
    }

    void unlock_write(const std::string& snap, const std::string& ns, const std::string& tbl) {
        lockFor(makeKey(snap, ns, tbl)).unlock();
    }

    void lock_read(const std::string& snap, const std::string& ns, const std::string& tbl) {
        lockFor(makeKey(snap, ns, tbl)).lock_shared();
    }

    void unlock_read(const std::string& snap, const std::string& ns, const std::string& tbl) {
        lockFor(makeKey(snap, ns, tbl)).unlock_shared();
    }

    /** Acquire write locks on multiple table keys in sorted order (deadlock prevention). */
    void lock_write_all(const std::vector<std::string>& keys) {
        std::vector<std::string> sorted = keys;
        std::sort(sorted.begin(), sorted.end());
        for (const auto& k : sorted) {
            lockFor(k).lock();
        }
    }

    void unlock_write_all(const std::vector<std::string>& keys) {
        for (const auto& k : keys) {
            // unlock_write_all does not need sorted order
            std::lock_guard<std::mutex> g(map_mutex_);
            auto it = locks_.find(k);
            if (it != locks_.end()) it->second.unlock();
        }
    }
};

} // namespace mdb
