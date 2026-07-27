#include "fragment_store.h"
#include <gtest/gtest.h>
#include <filesystem>
#include <vector>
#include <cstdint>

namespace fs = std::filesystem;

class FragmentStoreTest : public ::testing::Test {
protected:
    std::string tmpDir;

    void SetUp() override {
        tmpDir = fs::temp_directory_path().string() + "/mdb_test_" + std::to_string(getpid());
        fs::create_directories(tmpDir);
    }

    void TearDown() override {
        fs::remove_all(tmpDir);
    }
};

TEST_F(FragmentStoreTest, SaveAndLoad) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "home", "calendar", "startDate", 0};
    std::vector<uint8_t> data = {1, 2, 3, 4, 5};

    EXPECT_EQ(0, store.save(path, data.data(), data.size()));
    auto loaded = store.load(path);
    EXPECT_EQ(data, loaded);
}

TEST_F(FragmentStoreTest, ExistsAfterSave) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "work", "contacts", "email", 0};
    std::vector<uint8_t> data = {10, 20, 30};
    store.save(path, data.data(), data.size());
    EXPECT_TRUE(store.exists(path));
}

TEST_F(FragmentStoreTest, NotExistsBeforeSave) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "leisure", "notes", "body", 0};
    EXPECT_FALSE(store.exists(path));
}

TEST_F(FragmentStoreTest, RemoveFragment) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "home", "tasks", "title", 0};
    std::vector<uint8_t> data = {42};
    store.save(path, data.data(), data.size());
    EXPECT_TRUE(store.exists(path));
    store.remove(path);
    EXPECT_FALSE(store.exists(path));
}

TEST_F(FragmentStoreTest, SnapshotPath) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"snap1", "home", "calendar", "startDate", 2};
    std::vector<uint8_t> data = {7, 8, 9};
    store.save(path, data.data(), data.size());
    auto loaded = store.load(path);
    EXPECT_EQ(data, loaded);
}

TEST_F(FragmentStoreTest, LivePathUsesLiveSuffix) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "home", "calendar", "startDate", 0};
    EXPECT_NE(std::string::npos, store.resolveFilePath(path).find("_live"));
}
