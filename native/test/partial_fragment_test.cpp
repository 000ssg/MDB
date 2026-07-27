#include <gtest/gtest.h>
#include "fragment_store.h"
#include "fragment_flags.h"
#include "column_descriptor.h"
#include "tx_manager.h"
#include <cstring>
#include <filesystem>
#include <fstream>
#include <vector>

namespace fs = std::filesystem;
using namespace mdb;

// ── helpers ───────────────────────────────────────────────────────────────────

// Build a raw .pfrag byte array for testing.
// Rows: partialCount entries in rowIndex, each corresponding entry in colData.
// colData is raw per-row bytes (each row: flag + value), for fixed-width entries.
static std::vector<uint8_t> buildPfrag(
        int64_t fullRowCount,
        const std::vector<int32_t>& rowIndex,
        const std::vector<uint8_t>& colData,
        int32_t state = 0,
        int64_t lastChangeMs = 123456789LL) {
    int64_t partialCount = (int64_t)rowIndex.size();

    // row_flags: nibble-packed (we just zero them for simplicity)
    size_t rowFlagsSize = (size_t)((partialCount + 1) / 2);
    std::vector<uint8_t> rowFlags(rowFlagsSize, 0);

    uint32_t rowIndexBytes = (uint32_t)(partialCount * 4);

    // header content:
    //   fullRowCount(8) + partialCount(8) + state(4) + lastChangeMs(8)
    //   + rowIndexSize(4) + rowIndex(N*4) + rowFlagsSize(4) + rowFlags
    uint32_t hdrSize = (uint32_t)(8 + 8 + 4 + 8 + 4 + rowIndexBytes + 4 + rowFlagsSize);

    std::vector<uint8_t> out;
    out.resize(8 + 4 + hdrSize + colData.size(), 0);
    uint8_t* p = out.data();

    // magic
    std::memcpy(p, &PFRAG_MAGIC, 8); p += 8;
    // header_size
    std::memcpy(p, &hdrSize, 4); p += 4;
    // full_row_count
    std::memcpy(p, &fullRowCount, 8); p += 8;
    // partial_count
    std::memcpy(p, &partialCount, 8); p += 8;
    // state
    std::memcpy(p, &state, 4); p += 4;
    // last_change_ms
    std::memcpy(p, &lastChangeMs, 8); p += 8;
    // row_index_size
    std::memcpy(p, &rowIndexBytes, 4); p += 4;
    // row_index
    if (!rowIndex.empty()) {
        std::memcpy(p, rowIndex.data(), rowIndexBytes);
    }
    p += rowIndexBytes;
    // row_flags_size
    uint32_t rfs = (uint32_t)rowFlagsSize;
    std::memcpy(p, &rfs, 4); p += 4;
    // row_flags
    std::memcpy(p, rowFlags.data(), rowFlagsSize);
    p += rowFlagsSize;
    // column data
    std::memcpy(p, colData.data(), colData.size());

    return out;
}

// Build a LONG fixed-row entry: [flag(1)][value(8)]
static std::vector<uint8_t> makeLongRow(uint8_t flag, int64_t val) {
    std::vector<uint8_t> e(9);
    e[0] = flag;
    std::memcpy(e.data() + 1, &val, 8);
    return e;
}

// ── tests ─────────────────────────────────────────────────────────────────────

TEST(PartialFragment, test_parse_pfrag_header) {
    std::vector<int32_t> rowIndex = {2, 5, 9};
    std::vector<uint8_t> colData(rowIndex.size() * 9, 0); // 3 LONG rows
    auto pfrag = buildPfrag(20, rowIndex, colData, 1, 987654321LL);

    PartialFragmentHeader ph;
    size_t dataOffset = 0;
    ASSERT_TRUE(parsePartialHeader(pfrag.data(), pfrag.size(), ph, dataOffset));

    EXPECT_EQ(ph.fullRowCount, 20);
    EXPECT_EQ(ph.partialCount, 3);
    EXPECT_EQ(ph.state, 1);
    EXPECT_EQ(ph.lastChangeMs, 987654321LL);
    ASSERT_EQ(ph.rowIndex.size(), 3u);
    EXPECT_EQ(ph.rowIndex[0], 2);
    EXPECT_EQ(ph.rowIndex[1], 5);
    EXPECT_EQ(ph.rowIndex[2], 9);
    EXPECT_LT(dataOffset, pfrag.size()); // data section starts within buffer
}

TEST(PartialFragment, test_merge_partial_into_empty_full) {
    // Merge 3 rows into an empty full (fullRowCount=10, LONG entries)
    std::vector<int32_t> rowIndex = {1, 4, 7};
    std::vector<uint8_t> colData;
    int64_t v1 = 100, v2 = 200, v3 = 300;
    auto r1 = makeLongRow(FLAG_HAS_VALUE, v1);
    auto r2 = makeLongRow(FLAG_HAS_VALUE, v2);
    auto r3 = makeLongRow(FLAG_HAS_VALUE, v3);
    colData.insert(colData.end(), r1.begin(), r1.end());
    colData.insert(colData.end(), r2.begin(), r2.end());
    colData.insert(colData.end(), r3.begin(), r3.end());

    auto pfrag = buildPfrag(10, rowIndex, colData);

    PartialFragmentHeader ph;
    size_t dataOffset = 0;
    ASSERT_TRUE(parsePartialHeader(pfrag.data(), pfrag.size(), ph, dataOffset));

    ColumnDescriptor cd; cd.type = ColumnType::LONG;
    std::vector<uint8_t> emptyFull;
    auto merged = mergePartialIntoFull(ph,
        pfrag.data() + dataOffset, pfrag.size() - dataOffset,
        emptyFull, cd);

    // Result should have 10 LONG rows (10 * 9 bytes)
    ASSERT_EQ(merged.size(), 10u * 9u);

    // Check rows 1, 4, 7 have correct values
    auto checkRow = [&](int idx, uint8_t expFlag, int64_t expVal) {
        const uint8_t* entry = merged.data() + idx * 9;
        EXPECT_EQ(entry[0], expFlag) << "row " << idx << " flag";
        int64_t gotVal;
        std::memcpy(&gotVal, entry + 1, 8);
        EXPECT_EQ(gotVal, expVal) << "row " << idx << " value";
    };
    checkRow(1, FLAG_HAS_VALUE, v1);
    checkRow(4, FLAG_HAS_VALUE, v2);
    checkRow(7, FLAG_HAS_VALUE, v3);

    // Other rows should be zero (NO_VALUE flag = 0)
    for (int i : {0, 2, 3, 5, 6, 8, 9}) {
        EXPECT_EQ(merged[i * 9], FLAG_NO_VALUE) << "row " << i << " should be NO_VALUE";
    }
}

TEST(PartialFragment, test_merge_partial_into_existing_full) {
    // Full fragment with 20 LONG rows (all HAS_VALUE = 99)
    ColumnDescriptor cd; cd.type = ColumnType::LONG;
    std::vector<uint8_t> fullData(20 * 9, 0);
    int64_t initVal = 99;
    for (int i = 0; i < 20; i++) {
        fullData[i * 9] = FLAG_HAS_VALUE;
        std::memcpy(fullData.data() + i * 9 + 1, &initVal, 8);
    }

    // Partial: update rows 5, 10, 15 with new values
    std::vector<int32_t> rowIndex = {5, 10, 15};
    std::vector<uint8_t> colData;
    int64_t nv5 = 500, nv10 = 1000, nv15 = 1500;
    for (auto v : {nv5, nv10, nv15}) {
        auto r = makeLongRow(FLAG_HAS_VALUE, v);
        colData.insert(colData.end(), r.begin(), r.end());
    }
    auto pfrag = buildPfrag(20, rowIndex, colData);

    PartialFragmentHeader ph;
    size_t dataOffset = 0;
    ASSERT_TRUE(parsePartialHeader(pfrag.data(), pfrag.size(), ph, dataOffset));

    auto merged = mergePartialIntoFull(ph,
        pfrag.data() + dataOffset, pfrag.size() - dataOffset,
        fullData, cd);

    ASSERT_EQ(merged.size(), 20u * 9u);

    // Rows 5, 10, 15 updated
    auto getVal = [&](int idx) {
        int64_t v; std::memcpy(&v, merged.data() + idx * 9 + 1, 8); return v;
    };
    EXPECT_EQ(getVal(5),  nv5);
    EXPECT_EQ(getVal(10), nv10);
    EXPECT_EQ(getVal(15), nv15);

    // Other rows still 99
    for (int i = 0; i < 20; i++) {
        if (i == 5 || i == 10 || i == 15) continue;
        EXPECT_EQ(getVal(i), initVal) << "row " << i << " should be unchanged";
    }
}

TEST(PartialFragment, test_save_pfrag_merges_on_disk) {
    // Create a temp directory, save a .pfrag via FileFragmentStore, verify .sfrag on disk
    auto tmpDir = fs::temp_directory_path() / ("mdb_pfrag_test_" + std::to_string(::getpid()));
    fs::create_directories(tmpDir);
    struct Cleanup { fs::path p; ~Cleanup() { fs::remove_all(p); } } _c{tmpDir};

    FileFragmentStore store(tmpDir.string());

    FragmentPath fp;
    fp.snapshot = "_live";
    fp.ns = "testns";
    fp.table = "testtbl";
    fp.column = "col1";
    fp.fragmentId = 42;

    std::vector<int32_t> rowIndex = {0, 2};
    std::vector<uint8_t> colData;
    int64_t v0 = 111, v2 = 333;
    for (auto v : {v0, v2}) {
        auto r = makeLongRow(FLAG_HAS_VALUE, v);
        colData.insert(colData.end(), r.begin(), r.end());
    }
    auto pfrag = buildPfrag(5, rowIndex, colData);

    int rc = store.save(fp, pfrag.data(), pfrag.size());
    ASSERT_EQ(rc, 0) << "save() should succeed";

    // .sfrag should now exist at the target path
    std::string sfragPath = store.resolveFilePath(fp, true);
    EXPECT_TRUE(fs::exists(sfragPath)) << ".sfrag should exist after save of pfrag";

    // Load and verify merged data
    auto loaded = store.load(fp);
    ASSERT_FALSE(loaded.empty());

    // The loaded data should have STRUCT_MAGIC at start
    ASSERT_GE(loaded.size(), 8u);
    uint64_t magic;
    std::memcpy(&magic, loaded.data(), 8);
    EXPECT_EQ(magic, (uint64_t)0x4642445F42444D53ULL) << "STRUCT_MAGIC expected";
}

TEST(PartialFragment, test_commit_tx_with_pfrag) {
    // Write .pfrag to tx snapshot, call commitTx via FileFragmentStore save path
    auto tmpDir = fs::temp_directory_path() / ("mdb_pfrag_tx_" + std::to_string(::getpid()));
    fs::create_directories(tmpDir);
    struct Cleanup { fs::path p; ~Cleanup() { fs::remove_all(p); } } _c{tmpDir};

    // Build a .pfrag
    std::vector<int32_t> rowIndex = {3};
    std::vector<uint8_t> colData;
    int64_t val = 777;
    auto r = makeLongRow(FLAG_HAS_VALUE, val);
    colData.insert(colData.end(), r.begin(), r.end());
    auto pfrag = buildPfrag(5, rowIndex, colData);

    // Write .pfrag to tx snapshot directory manually
    std::string txSnap = "_tx_99_v0";
    fs::path txFragDir = tmpDir / txSnap / "ns1" / "tbl1" / "col1";
    fs::create_directories(txFragDir);
    fs::path pfragPath = txFragDir / "7.pfrag";
    {
        std::ofstream out(pfragPath, std::ios::binary);
        out.write(reinterpret_cast<const char*>(pfrag.data()),
                  static_cast<std::streamsize>(pfrag.size()));
    }

    // Commit tx
    TxManager txm;
    int rc = txm.commitTx(tmpDir.string(), txSnap, "_live");
    EXPECT_EQ(rc, 0) << "commitTx should succeed";

    // Tx snapshot dir should be removed
    EXPECT_FALSE(fs::exists(tmpDir / txSnap));

    // .sfrag should exist in _live
    fs::path sfragTarget = tmpDir / "_live" / "ns1" / "tbl1" / "col1" / "7.sfrag";
    EXPECT_TRUE(fs::exists(sfragTarget)) << "merged .sfrag should exist in target snapshot";
}
