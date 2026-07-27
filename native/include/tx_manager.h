#pragma once
#include "mdb_types.h"
#include <string>
#include <mutex>
#include <atomic>
#include <unordered_map>
#include <vector>
#include <filesystem>

namespace mdb {

/**
 * Server-side optimistic concurrency transaction manager.
 *
 * commitTx scans all .frag files under basePath/txSnapshot/, checks version
 * conflicts, copies each to basePath/targetSnapshot/, then deletes the tx
 * snapshot directory.
 *
 * rollbackTx simply deletes all files under basePath/txSnapshot/.
 *
 * Thread-safe: commitTx and rollbackTx serialize on an internal mutex.
 */
class TxManager {
public:
    TxManager() = default;

    /** Reserved namespace whose fragments are never committed to live. */
    static constexpr const char* TEMP_NAMESPACE = "_temp";

    /**
     * @return 0  = committed successfully
     *         -1 = conflict detected (caller should respond with ERROR)
     *         -2 = I/O error
     *         -3 = type validation failure
     */
    int commitTx(const std::string& basePath,
                 const std::string& txSnapshot,
                 const std::string& targetSnapshot);

    void rollbackTx(const std::string& basePath,
                    const std::string& txSnapshot);

private:
    std::mutex mu_;
    std::atomic<int64_t> globalVersion_{0};
    std::unordered_map<std::string, int64_t> fragmentVersions_;  // canonicalPath -> commitVersion

    struct TxFragment {
        std::filesystem::path txPath;      // full path to file in tx snapshot
        std::filesystem::path targetPath;  // full path in target snapshot
        std::string canonicalKey;          // key for fragmentVersions_
    };

    std::vector<TxFragment> listTxFragments(const std::string& basePath,
                                            const std::string& txSnapshot,
                                            const std::string& targetSnapshot);
};

} // namespace mdb
