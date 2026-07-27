#include <gtest/gtest.h>
#include "tx_manager.h"
#include <filesystem>
#include <fstream>

namespace fs = std::filesystem;

static void writeFragment(const fs::path& dir, const std::string& ns,
                          const std::string& table, const std::string& col,
                          long id, const std::string& content) {
    fs::path p = dir / ns / table / col;
    fs::create_directories(p);
    std::ofstream f(p / (std::to_string(id) + ".frag"), std::ios::binary);
    f.write(content.data(), content.size());
}

static bool fragmentExists(const fs::path& base, const std::string& snapshot,
                            const std::string& ns, const std::string& table,
                            const std::string& col, long id) {
    return fs::exists(base / snapshot / ns / table / col / (std::to_string(id) + ".frag"));
}

// ── 1. _temp fragments are NOT copied to live on commit ───────────────────────

TEST(TxManagerTempTest, TempFragmentsSkippedOnCommit) {
    fs::path tmp = fs::temp_directory_path() / ("mdb_txtemp_" + std::to_string(::getpid()));
    fs::create_directories(tmp);

    mdb::TxManager tm;
    std::string txSnap = "_tx_test_v0";
    fs::path txDir = tmp / txSnap;

    // Write public fragment
    writeFragment(txDir, "public", "events", "ts", 1L, "public-data");
    // Write _temp fragment
    writeFragment(txDir, "_temp", "scratch", "v", 2L, "temp-data");

    int rc = tm.commitTx(tmp.string(), txSnap, "_live");
    EXPECT_EQ(rc, 0);

    // public should be in _live
    EXPECT_TRUE(fragmentExists(tmp, "_live", "public", "events", "ts", 1L));
    // _temp should NOT be in _live
    EXPECT_FALSE(fragmentExists(tmp, "_live", "_temp", "scratch", "v", 2L));

    fs::remove_all(tmp);
}

// ── 2. Rollback deletes tx snapshot including _temp fragments ─────────────────

TEST(TxManagerTempTest, TempFragmentsCleanedOnRollback) {
    fs::path tmp = fs::temp_directory_path() / ("mdb_txtemp2_" + std::to_string(::getpid()));
    fs::create_directories(tmp);

    mdb::TxManager tm;
    std::string txSnap = "_tx_rollback_v0";
    fs::path txDir = tmp / txSnap;

    writeFragment(txDir, "_temp", "scratch", "v", 1L, "temp-data");

    tm.rollbackTx(tmp.string(), txSnap);

    // tx snapshot dir should be gone
    EXPECT_FALSE(fs::exists(txDir));

    fs::remove_all(tmp);
}
