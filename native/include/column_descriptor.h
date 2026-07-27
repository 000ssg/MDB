#pragma once
#include "nlohmann/json.hpp"
#include <string>
#include <vector>
#include <filesystem>
#include <limits>
#include <fstream>
#include <stdexcept>

namespace mdb {

enum class ColumnType {
    TEXT, BYTE, CHAR, INT, LONG, DOUBLE, BOOLEAN, REFERENCE, BYTE_ARRAY
};

inline std::string columnTypeName(ColumnType t) {
    switch (t) {
        case ColumnType::TEXT:       return "TEXT";
        case ColumnType::BYTE:       return "BYTE";
        case ColumnType::CHAR:       return "CHAR";
        case ColumnType::INT:        return "INT";
        case ColumnType::LONG:       return "LONG";
        case ColumnType::DOUBLE:     return "DOUBLE";
        case ColumnType::BOOLEAN:    return "BOOLEAN";
        case ColumnType::REFERENCE:  return "REFERENCE";
        case ColumnType::BYTE_ARRAY: return "BYTE_ARRAY";
    }
    return "UNKNOWN";
}

inline ColumnType columnTypeFromName(const std::string& name) {
    if (name == "TEXT")       return ColumnType::TEXT;
    if (name == "BYTE")       return ColumnType::BYTE;
    if (name == "CHAR")       return ColumnType::CHAR;
    if (name == "INT")        return ColumnType::INT;
    if (name == "LONG")       return ColumnType::LONG;
    if (name == "DOUBLE")     return ColumnType::DOUBLE;
    if (name == "BOOLEAN")    return ColumnType::BOOLEAN;
    if (name == "REFERENCE")  return ColumnType::REFERENCE;
    if (name == "BYTE_ARRAY") return ColumnType::BYTE_ARRAY;
    return ColumnType::TEXT;
}

struct ColumnDescriptor {
    std::string name;
    ColumnType  type        = ColumnType::TEXT;
    bool        nullable    = true;
    std::string defaultValue;         // empty = no default; raw string representation
    int         maxLength   = -1;     // TEXT
    double      minNumValue = std::numeric_limits<double>::lowest();
    double      maxNumValue = std::numeric_limits<double>::max();
    std::string referencedNamespace;
    std::string referencedTable;
    int         rowBits     = 32;     // REFERENCE
    int         maxBytes    = -1;     // BYTE_ARRAY
    bool        cascade_delete    = false; // REFERENCE: cascade deletes to referring rows
    bool        indexed           = false; // values are rank-prefixed; enables fast search
    bool        unique            = false; // single-column primary key
    bool        composite_unique  = false; // participates in multi-column primary key

    int  fragmentBits()  const { return 63 - rowBits; }
    long maxRowIndex()   const { return (1LL << rowBits) - 1; }
    long maxFragmentId() const { return (1LL << fragmentBits()) - 1; }

    bool isValidReference(int64_t ref) const {
        if (ref <= 0) return false;
        if (ref < 0) return false; // MSB set (negative)
        int64_t fragId = static_cast<int64_t>(static_cast<uint64_t>(ref) >> rowBits);
        return fragId >= 1;
    }

    static ColumnDescriptor fromJson(const nlohmann::json& j) {
        ColumnDescriptor cd;
        cd.name     = j.value("name",     "");
        cd.type     = columnTypeFromName(j.value("type", "TEXT"));
        cd.nullable = j.value("nullable", true);
        cd.rowBits  = j.value("rowBits",  32);
        if (j.contains("maxLength") && !j["maxLength"].is_null())
            cd.maxLength = j["maxLength"].get<int>();
        if (j.contains("minValue") && !j["minValue"].is_null())
            cd.minNumValue = j["minValue"].get<double>();
        if (j.contains("maxValue") && !j["maxValue"].is_null())
            cd.maxNumValue = j["maxValue"].get<double>();
        if (j.contains("referencedNamespace") && !j["referencedNamespace"].is_null())
            cd.referencedNamespace = j["referencedNamespace"].get<std::string>();
        if (j.contains("referencedTable") && !j["referencedTable"].is_null())
            cd.referencedTable = j["referencedTable"].get<std::string>();
        if (j.contains("maxBytes") && !j["maxBytes"].is_null())
            cd.maxBytes = j["maxBytes"].get<int>();
        if (j.contains("defaultValue") && j["defaultValue"].is_string())
            cd.defaultValue = j["defaultValue"].get<std::string>();
        if (j.contains("cascadeDelete") && j["cascadeDelete"].is_boolean())
            cd.cascade_delete = j["cascadeDelete"].get<bool>();
        if (j.contains("indexed") && j["indexed"].is_boolean())
            cd.indexed = j["indexed"].get<bool>();
        if (j.contains("unique") && j["unique"].is_boolean())
            cd.unique = j["unique"].get<bool>();
        if (j.contains("compositeUnique") && j["compositeUnique"].is_boolean())
            cd.composite_unique = j["compositeUnique"].get<bool>();
        // unique/compositeUnique implies indexed
        if (cd.unique || cd.composite_unique) cd.indexed = true;
        return cd;
    }

    nlohmann::json toJson() const {
        nlohmann::json j;
        j["name"]     = name;
        j["type"]     = columnTypeName(type);
        j["nullable"] = nullable;
        j["rowBits"]  = rowBits;
        if (!defaultValue.empty()) j["defaultValue"] = defaultValue;
        if (maxLength >= 0)   j["maxLength"] = maxLength;
        if (minNumValue != std::numeric_limits<double>::lowest()) j["minValue"] = minNumValue;
        if (maxNumValue != std::numeric_limits<double>::max())    j["maxValue"] = maxNumValue;
        if (!referencedNamespace.empty()) j["referencedNamespace"] = referencedNamespace;
        if (!referencedTable.empty())     j["referencedTable"] = referencedTable;
        if (maxBytes >= 0)    j["maxBytes"] = maxBytes;
        if (cascade_delete)    j["cascadeDelete"] = cascade_delete;
        if (indexed)           j["indexed"] = indexed;
        if (unique)            j["unique"] = unique;
        if (composite_unique)  j["compositeUnique"] = composite_unique;
        return j;
    }
};

struct TableDescriptor {
    std::string                   ns;
    std::string                   table;
    std::vector<ColumnDescriptor> columns;

    const ColumnDescriptor* column(const std::string& name) const {
        for (const auto& c : columns) {
            if (c.name == name) return &c;
        }
        return nullptr;
    }

    static TableDescriptor fromJson(const nlohmann::json& j) {
        TableDescriptor td;
        td.ns    = j.value("namespace", "");
        td.table = j.value("table", "");
        if (j.contains("columns") && j["columns"].is_array()) {
            for (const auto& col : j["columns"]) {
                td.columns.push_back(ColumnDescriptor::fromJson(col));
            }
        }
        return td;
    }

    static TableDescriptor fromJsonFile(const std::filesystem::path& path) {
        std::ifstream f(path);
        if (!f.is_open()) throw std::runtime_error("Cannot open: " + path.string());
        nlohmann::json j = nlohmann::json::parse(f);
        return fromJson(j);
    }

    void toJsonFile(const std::filesystem::path& path) const {
        nlohmann::json j;
        j["namespace"] = ns;
        j["table"]     = table;
        auto& cols = j["columns"] = nlohmann::json::array();
        for (const auto& c : columns) cols.push_back(c.toJson());
        std::filesystem::create_directories(path.parent_path());
        std::ofstream f(path);
        f << j.dump(2);
    }

    /**
     * Load schema from basePath/snapshot/ns/table/_schema.json.
     * Falls back to _live snapshot if not found.
     */
    static bool tryLoad(const std::string& basePath,
                        const std::string& snapshot,
                        const std::string& ns,
                        const std::string& tbl,
                        TableDescriptor& out) {
        auto snapDir = snapshot.empty() ? "_live" : snapshot;
        std::filesystem::path p = std::filesystem::path(basePath)
            / snapDir / ns / tbl / "_schema.json";
        if (std::filesystem::exists(p)) {
            out = fromJsonFile(p);
            return true;
        }
        // Fall back to _live
        if (snapDir != "_live") {
            p = std::filesystem::path(basePath) / "_live" / ns / tbl / "_schema.json";
            if (std::filesystem::exists(p)) {
                out = fromJsonFile(p);
                return true;
            }
        }
        return false;
    }
};

} // namespace mdb
