#include "fragment_flags.h"
#include "column_descriptor.h"
#include <gtest/gtest.h>
#include <sstream>

using namespace mdb;

// ── valueState / isModified / makeFlag ───────────────────────────────────────

TEST(FragmentFlags, ValueStateExtraction) {
    EXPECT_EQ(valueState(0x00), FLAG_NO_VALUE);
    EXPECT_EQ(valueState(0x01), FLAG_NULL);
    EXPECT_EQ(valueState(0x02), FLAG_DEFAULT);
    EXPECT_EQ(valueState(0x03), FLAG_HAS_VALUE);
    // Modified bit must not affect value state
    EXPECT_EQ(valueState(0x80), FLAG_NO_VALUE);
    EXPECT_EQ(valueState(0x81), FLAG_NULL);
    EXPECT_EQ(valueState(0x82), FLAG_DEFAULT);
    EXPECT_EQ(valueState(0x83), FLAG_HAS_VALUE);
    // Reserved bits must not affect value state
    EXPECT_EQ(valueState(0x7B), FLAG_HAS_VALUE); // 0111_1011 & 0x07 = 3
}

TEST(FragmentFlags, IsModified) {
    EXPECT_FALSE(isModified(0x00));
    EXPECT_FALSE(isModified(0x03));
    EXPECT_FALSE(isModified(0x7F));
    EXPECT_TRUE(isModified(0x80));
    EXPECT_TRUE(isModified(0x83));
    EXPECT_TRUE(isModified(0xFF));
}

TEST(FragmentFlags, MakeFlag) {
    EXPECT_EQ(makeFlag(FLAG_NO_VALUE,  false), 0x00);
    EXPECT_EQ(makeFlag(FLAG_NULL,      false), 0x01);
    EXPECT_EQ(makeFlag(FLAG_DEFAULT,   false), 0x02);
    EXPECT_EQ(makeFlag(FLAG_HAS_VALUE, false), 0x03);
    EXPECT_EQ(makeFlag(FLAG_NO_VALUE,  true),  0x80);
    EXPECT_EQ(makeFlag(FLAG_NULL,      true),  0x81);
    EXPECT_EQ(makeFlag(FLAG_DEFAULT,   true),  0x82);
    EXPECT_EQ(makeFlag(FLAG_HAS_VALUE, true),  0x83);
}

TEST(FragmentFlags, IsAbsent) {
    EXPECT_TRUE(isAbsent(makeFlag(FLAG_NO_VALUE, false)));
    EXPECT_TRUE(isAbsent(makeFlag(FLAG_NULL,     false)));
    EXPECT_TRUE(isAbsent(makeFlag(FLAG_NO_VALUE, true)));
    EXPECT_TRUE(isAbsent(makeFlag(FLAG_NULL,     true)));
    EXPECT_FALSE(isAbsent(makeFlag(FLAG_DEFAULT,   false)));
    EXPECT_FALSE(isAbsent(makeFlag(FLAG_HAS_VALUE, false)));
    EXPECT_FALSE(isAbsent(makeFlag(FLAG_HAS_VALUE, true)));
}

// ── ColumnDescriptor defaultValue JSON round-trip ────────────────────────────

TEST(ColumnDescriptor, DefaultValueRoundTrip) {
    ColumnDescriptor cd;
    cd.name         = "price";
    cd.type         = ColumnType::DOUBLE;
    cd.defaultValue = "0.0";

    nlohmann::json j = cd.toJson();
    ASSERT_TRUE(j.contains("defaultValue"));
    EXPECT_EQ(j["defaultValue"].get<std::string>(), "0.0");

    ColumnDescriptor cd2 = ColumnDescriptor::fromJson(j);
    EXPECT_EQ(cd2.defaultValue, "0.0");
}

TEST(ColumnDescriptor, NoDefaultValueOmittedFromJson) {
    ColumnDescriptor cd;
    cd.name = "qty";
    cd.type = ColumnType::INT;
    // defaultValue is empty string = no default

    nlohmann::json j = cd.toJson();
    EXPECT_FALSE(j.contains("defaultValue"));

    ColumnDescriptor cd2 = ColumnDescriptor::fromJson(j);
    EXPECT_TRUE(cd2.defaultValue.empty());
}

TEST(ColumnDescriptor, DefaultValuePreservedThroughTableDescriptor) {
    nlohmann::json tableJson = R"({
        "namespace": "ns",
        "table": "t",
        "columns": [
            {"name": "col1", "type": "TEXT", "defaultValue": "hello"},
            {"name": "col2", "type": "INT"}
        ]
    })"_json;

    TableDescriptor td = TableDescriptor::fromJson(tableJson);
    ASSERT_EQ(td.columns.size(), 2u);
    EXPECT_EQ(td.columns[0].defaultValue, "hello");
    EXPECT_TRUE(td.columns[1].defaultValue.empty());

    // Round-trip through JSON
    nlohmann::json j2;
    j2["namespace"] = td.ns;
    j2["table"]     = td.table;
    auto& cols = j2["columns"] = nlohmann::json::array();
    for (const auto& c : td.columns) cols.push_back(c.toJson());

    TableDescriptor td2 = TableDescriptor::fromJson(j2);
    EXPECT_EQ(td2.columns[0].defaultValue, "hello");
    EXPECT_TRUE(td2.columns[1].defaultValue.empty());
}
