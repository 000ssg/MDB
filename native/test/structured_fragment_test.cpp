#include "fragment_store.h"
#include "shmem_layout.h"
#include <gtest/gtest.h>
#include <filesystem>
#include <vector>
#include <cstdint>
#include <cstring>
#include <algorithm>

namespace fs = std::filesystem;

// ── helpers ───────────────────────────────────────────────────────────────────

static void writeLE64(uint8_t* buf, int64_t val) {
    for (int i = 0; i < 8; i++) buf[i] = static_cast<uint8_t>(val >> (8 * i));
}
static void writeLE32(uint8_t* buf, int32_t val) {
    for (int i = 0; i < 4; i++) buf[i] = static_cast<uint8_t>(val >> (8 * i));
}

/**
 * Build a minimal structured payload (STRUCT_MAGIC + header + raw data).
 * Encodes: magic(8) + headerSize(4) + minSize(4) + min + maxSize(4) + max +
 *          counts(5×8) + state(4) + lastChangeMs(8) + rowFlagsSize(4) + data
 */
static std::vector<uint8_t> makeStructuredPayload(
    const std::vector<uint8_t>& minVal,
    const std::vector<uint8_t>& maxVal,
    int64_t countAll,
    const std::vector<uint8_t>& data)
{
    // Build header body (without the 8-byte magic and 4-byte headerSize prefix)
    std::vector<uint8_t> headerBody;
    auto appendLE32 = [&](int32_t v) {
        uint8_t b[4]; writeLE32(b, v);
        headerBody.insert(headerBody.end(), b, b + 4);
    };
    auto appendLE64 = [&](int64_t v) {
        uint8_t b[8]; writeLE64(b, v);
        headerBody.insert(headerBody.end(), b, b + 8);
    };
    auto appendBytes = [&](const std::vector<uint8_t>& arr) {
        appendLE32(static_cast<int32_t>(arr.size()));
        headerBody.insert(headerBody.end(), arr.begin(), arr.end());
    };

    appendBytes(minVal);
    appendBytes(maxVal);
    appendLE64(countAll); // countAll
    appendLE64(0);        // countInserted
    appendLE64(0);        // countModified
    appendLE64(0);        // countDeleted
    appendLE64(0);        // countUpserted
    appendLE32(0);        // state = NEW
    appendLE64(0);        // lastChangeMs
    appendLE32(0);        // rowFlagsSize = 0 (no flags)

    // header_size = byte count of header body only (NOT including magic+header_size prefix)
    int32_t headerSize = static_cast<int32_t>(headerBody.size());

    std::vector<uint8_t> out;
    out.resize(8 + 4 + headerBody.size() + data.size());
    // magic
    int64_t magic = static_cast<int64_t>(mdb::shmem::STRUCT_MAGIC);
    writeLE64(out.data(), magic);
    // headerSize
    writeLE32(out.data() + 8, headerSize);
    // header body
    std::copy(headerBody.begin(), headerBody.end(), out.begin() + 12);
    // data
    std::copy(data.begin(), data.end(), out.begin() + 12 + headerBody.size());
    return out;
}

// ── fixture ───────────────────────────────────────────────────────────────────

class StructuredFragmentTest : public ::testing::Test {
protected:
    std::string tmpDir;

    void SetUp() override {
        tmpDir = fs::temp_directory_path().string()
               + "/mdb_sfrag_test_" + std::to_string(getpid());
        fs::create_directories(tmpDir);
    }

    void TearDown() override {
        fs::remove_all(tmpDir);
    }
};

// ── tests ─────────────────────────────────────────────────────────────────────

TEST_F(StructuredFragmentTest, Save_StructuredPayload_CreatesSfragFile) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "ns", "tbl", "col", 1};
    std::vector<uint8_t> data = {10, 20, 30};
    auto payload = makeStructuredPayload({0x00}, {0x0F}, 3, data);

    EXPECT_EQ(0, store.save(path, payload.data(), payload.size()));

    std::string sfragPath = store.resolveFilePath(path, true);
    EXPECT_TRUE(fs::exists(sfragPath)) << "Expected .sfrag file at: " << sfragPath;
}

TEST_F(StructuredFragmentTest, Load_StructuredPayload_RoundTrips) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "ns", "tbl", "col", 2};
    std::vector<uint8_t> innerData = {42, 43, 44};
    auto payload = makeStructuredPayload({5}, {95}, 1, innerData);

    store.save(path, payload.data(), payload.size());
    auto loaded = store.load(path);

    ASSERT_EQ(loaded.size(), payload.size());
    EXPECT_EQ(loaded, payload);
}

TEST_F(StructuredFragmentTest, Exists_AfterSave_ReturnsTrue) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "ns", "tbl", "col", 3};
    auto payload = makeStructuredPayload({0}, {100}, 5, {1, 2});
    store.save(path, payload.data(), payload.size());
    EXPECT_TRUE(store.exists(path));
}

TEST_F(StructuredFragmentTest, Remove_StructuredFragment_ExistsReturnsFalse) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "ns", "tbl", "col", 4};
    auto payload = makeStructuredPayload({0}, {50}, 2, {7, 8, 9});
    store.save(path, payload.data(), payload.size());
    EXPECT_TRUE(store.exists(path));
    EXPECT_EQ(0, store.remove(path));
    EXPECT_FALSE(store.exists(path));
}

TEST_F(StructuredFragmentTest, SearchContaining_ReturnsMatchingFragment) {
    mdb::FileFragmentStore store(tmpDir);
    // Fragment 0: [0, 9]; Fragment 1: [10, 19]; Fragment 2: [20, 29]
    for (int i = 0; i < 3; i++) {
        mdb::FragmentPath path{"", "ns", "tbl", "col", (int64_t) i};
        auto payload = makeStructuredPayload(
            {static_cast<uint8_t>(i * 10)},
            {static_cast<uint8_t>(i * 10 + 9)},
            10, {static_cast<uint8_t>(i)});
        store.save(path, payload.data(), payload.size());
    }

    // CONTAINING value 15 → only fragment 1 (min=10, max=19)
    auto ids = store.searchFragments(
        "", "ns", "tbl", {"col"},
        mdb::FragmentSearchOp::CONTAINING,
        {15}, {});
    ASSERT_EQ(1u, ids.size());
    EXPECT_EQ(1L, ids[0]);
}

TEST_F(StructuredFragmentTest, SearchBelow_ReturnsFragmentsWhoseMaxIsBelow) {
    mdb::FileFragmentStore store(tmpDir);
    // Frags 0-3 with min/max [i*10, i*10+9]
    for (int i = 0; i < 4; i++) {
        mdb::FragmentPath path{"", "ns", "tbl", "col", (int64_t) i};
        auto payload = makeStructuredPayload(
            {static_cast<uint8_t>(i * 10)},
            {static_cast<uint8_t>(i * 10 + 9)},
            1, {});
        store.save(path, payload.data(), payload.size());
    }
    // BELOW 20 → fragments 0 (max=9) and 1 (max=19)
    auto ids = store.searchFragments(
        "", "ns", "tbl", {"col"},
        mdb::FragmentSearchOp::BELOW,
        {20}, {});
    EXPECT_EQ(2u, ids.size());
    std::sort(ids.begin(), ids.end());
    EXPECT_EQ(0L, ids[0]);
    EXPECT_EQ(1L, ids[1]);
}

TEST_F(StructuredFragmentTest, SearchInRange_MultiColumn_Intersects) {
    mdb::FileFragmentStore store(tmpDir);
    // Column A: fragments 0-9
    for (int i = 0; i < 10; i++) {
        mdb::FragmentPath p{"", "ns", "tbl", "colA", (int64_t) i};
        auto payload = makeStructuredPayload(
            {static_cast<uint8_t>(i * 10)},
            {static_cast<uint8_t>(i * 10 + 9)},
            1, {});
        store.save(p, payload.data(), payload.size());
    }
    // Column B: only fragments 3-7
    for (int i = 3; i <= 7; i++) {
        mdb::FragmentPath p{"", "ns", "tbl", "colB", (int64_t) i};
        auto payload = makeStructuredPayload(
            {static_cast<uint8_t>(i * 10)},
            {static_cast<uint8_t>(i * 10 + 9)},
            1, {});
        store.save(p, payload.data(), payload.size());
    }

    // IN_RANGE [40, 60] intersects frags 4, 5, 6 (in both columns)
    auto ids = store.searchFragments(
        "", "ns", "tbl", {"colA", "colB"},
        mdb::FragmentSearchOp::IN_RANGE,
        {40}, {60});
    std::sort(ids.begin(), ids.end());
    ASSERT_EQ(3u, ids.size());
    EXPECT_EQ(4L, ids[0]);
    EXPECT_EQ(5L, ids[1]);
    EXPECT_EQ(6L, ids[2]);
}

TEST_F(StructuredFragmentTest, SearchAbove_ReturnsFragmentsWhoseMinIsAbove) {
    mdb::FileFragmentStore store(tmpDir);
    for (int i = 0; i < 5; i++) {
        mdb::FragmentPath path{"", "ns", "tbl", "col", (int64_t) i};
        auto payload = makeStructuredPayload(
            {static_cast<uint8_t>(i * 10)},
            {static_cast<uint8_t>(i * 10 + 9)},
            1, {});
        store.save(path, payload.data(), payload.size());
    }
    // ABOVE 29 → frags 3 (min=30) and 4 (min=40)
    auto ids = store.searchFragments(
        "", "ns", "tbl", {"col"},
        mdb::FragmentSearchOp::ABOVE,
        {29}, {});
    std::sort(ids.begin(), ids.end());
    ASSERT_EQ(2u, ids.size());
    EXPECT_EQ(3L, ids[0]);
    EXPECT_EQ(4L, ids[1]);
}

TEST_F(StructuredFragmentTest, DeletedFragment_NotReturnedInSearch) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "ns", "tbl", "col", 99};
    auto payload = makeStructuredPayload({50}, {60}, 1, {1});
    store.save(path, payload.data(), payload.size());

    store.remove(path);

    auto ids = store.searchFragments(
        "", "ns", "tbl", {"col"},
        mdb::FragmentSearchOp::CONTAINING,
        {55}, {});
    EXPECT_TRUE(ids.empty());
}

TEST_F(StructuredFragmentTest, PlainFragment_SearchReturnsEmpty) {
    mdb::FileFragmentStore store(tmpDir);
    mdb::FragmentPath path{"", "ns", "tbl", "col", 42};
    // Save a plain (non-structured) payload
    std::vector<uint8_t> plain = {1, 2, 3, 4, 5};
    store.save(path, plain.data(), plain.size());
    // Plain frags are .frag files; search only considers .sfrag files
    auto ids = store.searchFragments(
        "", "ns", "tbl", {"col"},
        mdb::FragmentSearchOp::ABOVE_OR_EQUAL,
        {0}, {});
    // Plain fragment should NOT appear in structured search
    EXPECT_TRUE(ids.empty());
}
