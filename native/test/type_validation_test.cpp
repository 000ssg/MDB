#include "column_descriptor.h"
#include "fragment_flags.h"
#include "type_validator.h"
#include <gtest/gtest.h>
#include <cstring>
#include <cstdint>
#include <vector>

using namespace mdb;

// ─── Column value encoding helpers ────────────────────────────────────────────

// Comparable INT encoding: XOR 0x80000000, big-endian
static std::vector<uint8_t> encodeInt(int32_t v) {
    uint32_t u = static_cast<uint32_t>(v) ^ 0x80000000u;
    return { (uint8_t)(u >> 24), (uint8_t)(u >> 16), (uint8_t)(u >> 8), (uint8_t)u };
}

// Build fixed-size row data: [flag(1)][value(N)]
static std::vector<uint8_t> buildIntEntry(int32_t value) {
    auto enc = encodeInt(value);
    std::vector<uint8_t> entry;
    entry.push_back(FLAG_HAS_VALUE); // 3
    entry.insert(entry.end(), enc.begin(), enc.end());
    return entry;
}

static std::vector<uint8_t> buildNullEntry(int valueSize) {
    std::vector<uint8_t> entry(1 + valueSize, 0);
    entry[0] = FLAG_NULL; // 1
    return entry;
}

static std::vector<uint8_t> concat(const std::vector<std::vector<uint8_t>>& parts) {
    std::vector<uint8_t> result;
    for (const auto& p : parts) result.insert(result.end(), p.begin(), p.end());
    return result;
}

// ─── Tests ────────────────────────────────────────────────────────────────────

TEST(TypeValidationTest, ValidIntValue) {
    ColumnDescriptor desc;
    desc.name       = "age";
    desc.type       = ColumnType::INT;
    desc.nullable   = true;
    desc.minNumValue = 0;
    desc.maxNumValue = 100;

    auto entry = buildIntEntry(42);
    TypeValidator validator;
    auto report = validator.validateFragment(entry.data(), entry.size(), desc, nullptr, 0, false);
    EXPECT_TRUE(report.passed);
    EXPECT_EQ(report.errors.size(), 0u);
}

TEST(TypeValidationTest, RangeViolationMin) {
    ColumnDescriptor desc;
    desc.name       = "age";
    desc.type       = ColumnType::INT;
    desc.nullable   = true;
    desc.minNumValue = 0;
    desc.maxNumValue = 100;

    auto entry = buildIntEntry(-5); // below 0
    TypeValidator validator;
    auto report = validator.validateFragment(entry.data(), entry.size(), desc, nullptr, 0, false);
    EXPECT_FALSE(report.passed);
    EXPECT_GT(report.errors.size(), 0u);
    EXPECT_NE(report.errors[0].message.find("minValue"), std::string::npos);
}

TEST(TypeValidationTest, NullableViolation) {
    ColumnDescriptor desc;
    desc.name     = "name";
    desc.type     = ColumnType::INT;
    desc.nullable = false;

    auto entry = buildNullEntry(4);
    TypeValidator validator;
    auto report = validator.validateFragment(entry.data(), entry.size(), desc, nullptr, 0, false);
    EXPECT_FALSE(report.passed);
    EXPECT_GT(report.errors.size(), 0u);
    EXPECT_NE(report.errors[0].message.find("null not allowed"), std::string::npos);
}

TEST(TypeValidationTest, FullReportCollectsAllErrors) {
    ColumnDescriptor desc;
    desc.name       = "age";
    desc.type       = ColumnType::INT;
    desc.nullable   = false;
    desc.minNumValue = 0;
    desc.maxNumValue = 10;

    // row0=null, row1=-5 (range), row2=20 (range)
    auto row0 = buildNullEntry(4);
    auto row1 = buildIntEntry(-5);
    auto row2 = buildIntEntry(20);
    auto data = concat({row0, row1, row2});

    TypeValidator validator;
    auto report = validator.validateFragment(data.data(), data.size(), desc, nullptr, 0, false);
    EXPECT_FALSE(report.passed);
    EXPECT_GE(report.errors.size(), 2u); // at least null + range errors
}

TEST(TypeValidationTest, FailFastStopsAtFirstError) {
    ColumnDescriptor desc;
    desc.name     = "val";
    desc.type     = ColumnType::INT;
    desc.nullable = false;

    auto row0 = buildNullEntry(4);
    auto row1 = buildNullEntry(4);
    auto data = concat({row0, row1});

    TypeValidator validator;
    auto report = validator.validateFragment(data.data(), data.size(), desc, nullptr, 0, true); // failFast
    EXPECT_FALSE(report.passed);
    EXPECT_EQ(report.errors.size(), 1u); // only first error
}

TEST(TypeValidationTest, ValidReferenceEncoding) {
    ColumnDescriptor desc;
    desc.name    = "ref";
    desc.type    = ColumnType::REFERENCE;
    desc.rowBits = 32;

    // fragId=5, rowIdx=10 → ref = (5 << 32) | 10
    int64_t ref = (5LL << 32) | 10LL;
    EXPECT_TRUE(desc.isValidReference(ref));
    EXPECT_FALSE(desc.isValidReference(0));
    EXPECT_FALSE(desc.isValidReference(-1));
}

TEST(TypeValidationTest, ColumnDescriptorJsonRoundTrip) {
    ColumnDescriptor orig;
    orig.name                = "myCol";
    orig.type                = ColumnType::INT;
    orig.nullable            = false;
    orig.minNumValue         = -100;
    orig.maxNumValue         = 100;
    orig.referencedNamespace = "";
    orig.referencedTable     = "";
    orig.rowBits             = 32;
    orig.maxLength           = -1;
    orig.maxBytes            = -1;

    auto j = orig.toJson();
    auto loaded = ColumnDescriptor::fromJson(j);

    EXPECT_EQ(loaded.name,     orig.name);
    EXPECT_EQ(loaded.type,     orig.type);
    EXPECT_EQ(loaded.nullable, orig.nullable);
    EXPECT_DOUBLE_EQ(loaded.minNumValue, orig.minNumValue);
    EXPECT_DOUBLE_EQ(loaded.maxNumValue, orig.maxNumValue);
}

TEST(TypeValidationTest, TableDescriptorFromJson) {
    nlohmann::json j = {
        {"namespace", "ns"},
        {"table", "tbl"},
        {"columns", nlohmann::json::array({
            {{"name", "id"}, {"type", "INT"}, {"nullable", false}},
            {{"name", "name"}, {"type", "TEXT"}, {"maxLength", 50}}
        })}
    };

    auto td = TableDescriptor::fromJson(j);
    EXPECT_EQ(td.ns, "ns");
    EXPECT_EQ(td.table, "tbl");
    EXPECT_EQ(td.columns.size(), 2u);

    const auto* id = td.column("id");
    ASSERT_NE(id, nullptr);
    EXPECT_EQ(id->type, ColumnType::INT);
    EXPECT_FALSE(id->nullable);

    const auto* name = td.column("name");
    ASSERT_NE(name, nullptr);
    EXPECT_EQ(name->type, ColumnType::TEXT);
    EXPECT_EQ(name->maxLength, 50);
}

TEST(TypeValidationTest, EmptyDataIsValid) {
    ColumnDescriptor desc;
    desc.name = "val";
    desc.type = ColumnType::INT;

    TypeValidator validator;
    auto report = validator.validateFragment(nullptr, 0, desc, nullptr, 0, false);
    EXPECT_TRUE(report.passed);
}
