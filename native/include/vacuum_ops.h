#pragma once
#include "column_descriptor.h"
#include "fragment_flags.h"
#include "nlohmann/json.hpp"
#include <filesystem>
#include <fstream>
#include <map>
#include <set>
#include <string>
#include <vector>
#include <chrono>
#include <cstring>
#include <iostream>

namespace mdb {
namespace fs = std::filesystem;

struct VacuumResult {
    int   tables_processed    = 0;
    long  fragments_before    = 0;
    long  fragments_after     = 0;
    long  rows_before         = 0;
    long  rows_after          = 0;
    long  references_updated  = 0;
    long  rows_deleted_cascade = 0;
    long  duration_ms         = 0;
};

// ── helpers ──────────────────────────────────────────────────────────────────

inline std::string snapDir(const std::string& snap) {
    return snap.empty() ? "_live" : snap;
}

/** List sub-directories of dir that don't start with '_'. */
inline std::vector<std::string> listDirs(const fs::path& dir) {
    std::vector<std::string> result;
    if (!fs::is_directory(dir)) return result;
    for (const auto& e : fs::directory_iterator(dir)) {
        if (e.is_directory() && e.path().filename().string()[0] != '_')
            result.push_back(e.path().filename().string());
    }
    return result;
}

/** List fragment IDs in a column directory (.frag or .sfrag files). */
inline std::vector<long> listFragIds(const fs::path& colDir) {
    std::vector<long> ids;
    if (!fs::is_directory(colDir)) return ids;
    for (const auto& e : fs::directory_iterator(colDir)) {
        if (!e.is_regular_file()) continue;
        std::string fn = e.path().filename().string();
        bool isFrag  = fn.size() > 5  && fn.substr(fn.size() - 5)  == ".frag";
        bool isSfrag = fn.size() > 6  && fn.substr(fn.size() - 6)  == ".sfrag";
        if (!isFrag && !isSfrag) continue;
        std::string numPart = isSfrag ? fn.substr(0, fn.size() - 6) : fn.substr(0, fn.size() - 5);
        try { ids.push_back(std::stol(numPart)); } catch (...) {}
    }
    // Deduplicate
    std::sort(ids.begin(), ids.end());
    ids.erase(std::unique(ids.begin(), ids.end()), ids.end());
    return ids;
}

inline bool tryLoadSchema(const fs::path& schemaPath, TableDescriptor& out) {
    if (!fs::exists(schemaPath)) return false;
    try {
        std::ifstream f(schemaPath);
        nlohmann::json j = nlohmann::json::parse(f);
        out = TableDescriptor::fromJson(j);
        return true;
    } catch (...) {
        return false;
    }
}

/** Remap REFERENCE values in a fragment data buffer. Returns number of values changed. */
inline long remapReferenceValues(
        std::vector<uint8_t>& data,
        int rowBits,
        const std::map<long, long>& remap) {
    // REFERENCE is stored as 8-byte big-endian comparable encoding (XOR Long.MIN_VALUE)
    // Entry: [flag(1)][value(8)]  (no rank prefix in C++ fragment store)
    if (data.size() < 9) return 0;
    int entrySize = 9;
    int n = static_cast<int>(data.size() / entrySize);
    long updated = 0;
    for (int i = 0; i < n; i++) {
        int off = i * entrySize;
        uint8_t flag = data[off];
        if (isAbsent(flag)) continue;
        // Read 8-byte BE
        uint64_t encRef = 0;
        for (int b = 0; b < 8; b++)
            encRef = (encRef << 8) | data[off + 1 + b];
        // XOR with Long.MIN_VALUE to get raw ref
        uint64_t ref = encRef ^ 0x8000000000000000ULL;
        uint64_t oldFragId = ref >> rowBits;
        uint64_t rowIdx    = ref & ((1ULL << rowBits) - 1);
        auto it = remap.find(static_cast<long>(oldFragId));
        if (it != remap.end()) {
            uint64_t newRef    = (static_cast<uint64_t>(it->second) << rowBits) | rowIdx;
            uint64_t newEncRef = newRef ^ 0x8000000000000000ULL;
            for (int b = 0; b < 8; b++)
                data[off + 1 + b] = static_cast<uint8_t>(newEncRef >> (56 - b * 8));
            updated++;
        }
    }
    return updated;
}

// ── vacuum_snapshot ────────────────────────────────────────────────────────

/**
 * Compact fragment IDs for the given tables, update referring tables.
 * Returns VacuumResult with stats.
 */
inline VacuumResult vacuum_snapshot(
        const std::string& base_path,
        const std::string& snapshot,
        const std::string& namespace_,
        const std::vector<std::string>& tables) {
    auto t0 = std::chrono::steady_clock::now();
    VacuumResult res;

    std::string sd = snapDir(snapshot);
    fs::path basep(base_path);
    fs::path snapRoot = basep / sd;

    // Map: table -> (oldId -> newId)
    std::map<std::string, std::map<long, long>> remapByTable;

    for (const auto& table : tables) {
        fs::path tableDir = snapRoot / namespace_ / table;
        if (!fs::is_directory(tableDir)) continue;

        std::vector<std::string> cols = listDirs(tableDir);
        if (cols.empty()) continue;

        // Collect all fragment IDs across columns
        std::set<long> allFragIds;
        for (const auto& col : cols) {
            auto ids = listFragIds(tableDir / col);
            res.fragments_before += static_cast<long>(ids.size());
            for (long id : ids) allFragIds.insert(id);
        }

        // Build remap: assign consecutive IDs from 1
        std::map<long, long> remap;
        long newId = 1;
        for (long oldId : allFragIds) {
            if (oldId != newId) remap[oldId] = newId;
            newId++;
        }

        res.fragments_after += static_cast<long>(allFragIds.size());
        remapByTable[table] = remap;

        if (remap.empty()) { res.tables_processed++; continue; }

        // Compact: two-pass rename to avoid overwriting source
        for (const auto& col : cols) {
            fs::path colDir = tableDir / col;
            // Pass 1: move changed files to .vtmp
            for (long oldId : allFragIds) {
                auto it = remap.find(oldId);
                if (it == remap.end()) continue;
                for (const char* ext : {".sfrag", ".frag"}) {
                    fs::path src = colDir / (std::to_string(oldId) + ext);
                    if (!fs::exists(src)) continue;
                    fs::path tmp = colDir / (std::to_string(oldId) + std::string(ext) + ".vtmp");
                    try { fs::rename(src, tmp); } catch (...) {}
                }
            }
            // Pass 2: rename vtmp to final name
            for (long oldId : allFragIds) {
                auto it = remap.find(oldId);
                if (it == remap.end()) continue;
                long newI = it->second;
                for (const char* ext : {".sfrag", ".frag"}) {
                    fs::path tmp = colDir / (std::to_string(oldId) + std::string(ext) + ".vtmp");
                    if (!fs::exists(tmp)) continue;
                    fs::path dest = colDir / (std::to_string(newI) + ext);
                    try { fs::rename(tmp, dest); } catch (...) {}
                }
            }
        }
        res.tables_processed++;
    }

    // Fix references in all tables in the namespace
    std::vector<std::string> allTables = listDirs(snapRoot / namespace_);
    std::set<std::string> targetSet(tables.begin(), tables.end());

    for (const auto& refTable : allTables) {
        if (targetSet.count(refTable)) continue;
        fs::path schemaPath = snapRoot / namespace_ / refTable / "_schema.json";
        TableDescriptor td;
        if (!tryLoadSchema(schemaPath, td)) continue;

        for (const auto& col : td.columns) {
            if (col.type != ColumnType::REFERENCE) continue;
            if (col.referencedNamespace != namespace_) continue;
            auto remapIt = remapByTable.find(col.referencedTable);
            if (remapIt == remapByTable.end() || remapIt->second.empty()) continue;

            fs::path colDir = snapRoot / namespace_ / refTable / col.name;
            if (!fs::is_directory(colDir)) continue;

            for (long fragId : listFragIds(colDir)) {
                // Load file
                std::vector<uint8_t> data;
                std::string sfragPath = (colDir / (std::to_string(fragId) + ".sfrag")).string();
                std::string fragPath  = (colDir / (std::to_string(fragId) + ".frag")).string();
                bool isSfrag = false;
                std::string filePath;
                if (fs::exists(sfragPath)) { filePath = sfragPath; isSfrag = true; }
                else if (fs::exists(fragPath)) { filePath = fragPath; }
                else continue;

                // Read
                std::ifstream fi(filePath, std::ios::binary);
                data.assign(std::istreambuf_iterator<char>(fi), {});

                // For sfrag, the payload starts after the header
                // Header: magic(8) + headerSize(4) + ... = 12 + headerSize bytes
                size_t payloadOffset = 0;
                size_t payloadLen = data.size();
                if (isSfrag && data.size() >= 12) {
                    uint64_t magic = 0;
                    std::memcpy(&magic, data.data(), 8);
                    static constexpr uint64_t STRUCT_MAGIC = 0x4642445F42444D53ULL;
                    if (magic == STRUCT_MAGIC) {
                        uint32_t hdrSize = 0;
                        std::memcpy(&hdrSize, data.data() + 8, 4);
                        payloadOffset = 12 + hdrSize;
                        payloadLen = data.size() - payloadOffset;
                    }
                }

                // Remap payload
                std::vector<uint8_t> payload(data.begin() + payloadOffset, data.end());
                long updated = remapReferenceValues(payload, col.rowBits, remapIt->second);
                if (updated > 0) {
                    // Write back
                    std::copy(payload.begin(), payload.end(), data.begin() + payloadOffset);
                    std::string tmpPath = filePath + ".vtmp";
                    std::ofstream fo(tmpPath, std::ios::binary);
                    fo.write(reinterpret_cast<const char*>(data.data()), data.size());
                    fo.close();
                    fs::rename(tmpPath, filePath);
                    res.references_updated += updated;
                }
            }
        }
    }

    auto t1 = std::chrono::steady_clock::now();
    res.duration_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
    return res;
}

// ── drop_table ────────────────────────────────────────────────────────────

/**
 * Drop (or truncate) a table.
 *
 * @param drop_schema  true = delete _schema.json too; false = truncate data only
 * @param cascade      true = cascade-delete referring rows; false = error if inbound refs exist
 * @param error_out    set on error
 * @return true on success, false on failure
 */
inline bool drop_table(
        const std::string& base_path,
        const std::string& snapshot,
        const std::string& namespace_,
        const std::string& table,
        bool drop_schema,
        bool cascade,
        std::string& error_out) {
    std::string sd = snapDir(snapshot);
    fs::path basep(base_path);
    fs::path snapRoot = basep / sd;
    fs::path tableDir = snapRoot / namespace_ / table;

    // Find all tables with REFERENCE columns pointing to this table
    std::map<std::string, std::vector<ColumnDescriptor>> incomingRefs;
    for (const auto& otherTable : listDirs(snapRoot / namespace_)) {
        if (otherTable == table) continue;
        fs::path schemaPath = snapRoot / namespace_ / otherTable / "_schema.json";
        TableDescriptor td;
        if (!tryLoadSchema(schemaPath, td)) continue;
        std::vector<ColumnDescriptor> refs;
        for (const auto& col : td.columns) {
            if (col.type == ColumnType::REFERENCE
                    && col.referencedNamespace == namespace_
                    && col.referencedTable == table) {
                refs.push_back(col);
            }
        }
        if (!refs.empty()) incomingRefs[otherTable] = refs;
    }

    if (!incomingRefs.empty() && !cascade) {
        // Check if any column lacks cascadeDelete
        bool allCascade = true;
        for (const auto& entry : incomingRefs) {
            for (const auto& col : entry.second) {
                if (!col.cascade_delete) { allCascade = false; break; }
            }
            if (!allCascade) break;
        }
        if (!allCascade) {
            error_out = "ReferentialIntegrityException: table '" + table +
                        "' has non-cascade inbound references";
            return false;
        }
    }

    if (!incomingRefs.empty()) {
        // Cascade: delete all fragment files for the REFERENCE columns in referring tables
        for (const auto& entry : incomingRefs) {
            const std::string& refTable = entry.first;
            for (const auto& col : entry.second) {
                fs::path colDir = snapRoot / namespace_ / refTable / col.name;
                if (!fs::is_directory(colDir)) continue;
                for (const auto& e : fs::directory_iterator(colDir)) {
                    if (e.is_regular_file()) {
                        try { fs::remove(e.path()); } catch (...) {}
                    }
                }
            }
        }
    }

    // Delete all fragment files in the table directory
    if (fs::is_directory(tableDir)) {
        for (const auto& colEntry : fs::directory_iterator(tableDir)) {
            if (!colEntry.is_directory()) continue;
            std::string colName = colEntry.path().filename().string();
            if (colName[0] == '_') continue;
            for (const auto& fe : fs::directory_iterator(colEntry.path())) {
                if (fe.is_regular_file()) {
                    std::string fn = fe.path().filename().string();
                    bool isFrag  = fn.size() > 5 && fn.substr(fn.size() - 5) == ".frag";
                    bool isSfrag = fn.size() > 6 && fn.substr(fn.size() - 6) == ".sfrag";
                    if (isFrag || isSfrag) {
                        try { fs::remove(fe.path()); } catch (...) {}
                    }
                }
            }
        }
    }

    if (drop_schema) {
        fs::path schemaPath = tableDir / "_schema.json";
        try { fs::remove(schemaPath); } catch (...) {}
    }

    return true;
}

// ── search_rows ───────────────────────────────────────────────────────────────

/**
 * Row-level search: find rows where the given column matches the search predicate,
 * then project result_columns for each matching row.
 *
 * Algorithm mirrors Java FileFragmentStore.searchRows():
 *  1. Load .sfrag files for the search column; parse min/max from header.
 *  2. For each candidate fragment, do a linear scan of fixed-size entries.
 *  3. For matching rows, load each result_column fragment and extract the value.
 *  4. Return JSON: {"complete":true,"rows":[{"fragmentId":N,"rowIndex":N,"columns":{...}},...]}
 *
 * Only fixed-size (non-TEXT, non-BYTE_ARRAY) columns are supported for search.
 * Variable-size columns are skipped in the row scan.
 */
inline std::string search_rows_json(
        const std::string& base_path,
        const std::string& snapshot,
        const std::string& namespace_,
        const std::string& table,
        const std::vector<std::string>& search_columns,
        int search_op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2,
        const std::vector<std::string>& result_columns) {

    std::string sd = snapDir(snapshot);
    fs::path tableDir = fs::path(base_path) / sd / namespace_ / table;

    // Try to load table schema for column type info
    TableDescriptor td;
    bool hasSchema = tryLoadSchema(tableDir / "_schema.json", td);

    // Helper: compare byte vectors unsigned lexicographically
    auto compareUnsigned = [](const std::vector<uint8_t>& a, const std::vector<uint8_t>& b) -> int {
        size_t n = std::min(a.size(), b.size());
        for (size_t i = 0; i < n; i++) {
            if (a[i] < b[i]) return -1;
            if (a[i] > b[i]) return  1;
        }
        if (a.size() < b.size()) return -1;
        if (a.size() > b.size()) return  1;
        return 0;
    };

    // Match predicate on a single encoded value
    auto matchOp = [&](const std::vector<uint8_t>& enc) -> bool {
        switch (search_op) {
            case 0: // BELOW
                return compareUnsigned(enc, value1) < 0;
            case 1: // BELOW_OR_EQUAL
                return compareUnsigned(enc, value1) <= 0;
            case 2: // CONTAINING
                return compareUnsigned(enc, value1) == 0;
            case 3: // IN_RANGE
                return compareUnsigned(enc, value1) >= 0 && compareUnsigned(enc, value2) <= 0;
            case 4: // ABOVE_OR_EQUAL
                return compareUnsigned(enc, value1) >= 0;
            case 5: // ABOVE
                return compareUnsigned(enc, value1) > 0;
            case 6: // OUT_OF_RANGE
                return !(compareUnsigned(enc, value1) >= 0 && compareUnsigned(enc, value2) <= 0);
            default: return false;
        }
    };

    // Read min/max from .sfrag header (same format as Java StructuredPayload)
    static constexpr uint64_t STRUCT_MAGIC = 0x4642445F42444D53ULL;
    auto readMinMax = [&](const std::vector<uint8_t>& data,
                          std::vector<uint8_t>& outMin,
                          std::vector<uint8_t>& outMax) -> bool {
        if (data.size() < 20) return false;
        uint64_t magic = 0;
        std::memcpy(&magic, data.data(), 8);
        if (magic != STRUCT_MAGIC) return false;
        uint32_t hdrSize = 0;
        std::memcpy(&hdrSize, data.data() + 8, 4); // headerSize LE
        if (data.size() < 12 + hdrSize) return false;
        size_t pos = 12;
        uint32_t minSize = 0; std::memcpy(&minSize, data.data() + pos, 4); pos += 4;
        if (pos + minSize > data.size()) return false;
        outMin.assign(data.data() + pos, data.data() + pos + minSize); pos += minSize;
        uint32_t maxSize = 0; std::memcpy(&maxSize, data.data() + pos, 4); pos += 4;
        if (pos + maxSize > data.size()) return false;
        outMax.assign(data.data() + pos, data.data() + pos + maxSize);
        return true;
    };

    // Fragment min/max predicate
    auto fragMatchOp = [&](const std::vector<uint8_t>& fMin,
                            const std::vector<uint8_t>& fMax) -> bool {
        switch (search_op) {
            case 0: return compareUnsigned(fMax, value1) < 0;
            case 1: return compareUnsigned(fMax, value1) <= 0;
            case 2: return compareUnsigned(fMin, value1) <= 0 && compareUnsigned(value1, fMax) <= 0;
            case 3: return compareUnsigned(fMin, value2) <= 0 && compareUnsigned(value1, fMax) <= 0;
            case 4: return compareUnsigned(fMin, value1) >= 0;
            case 5: return compareUnsigned(fMin, value1) > 0;
            case 6: return !(compareUnsigned(fMin, value2) <= 0 && compareUnsigned(value1, fMax) <= 0);
            default: return false;
        }
    };

    // Load raw bytes from a .sfrag or .frag file
    auto loadFile = [](const fs::path& p) -> std::vector<uint8_t> {
        std::ifstream f(p, std::ios::binary);
        if (!f) return {};
        return std::vector<uint8_t>(std::istreambuf_iterator<char>(f), {});
    };

    // Get the payload portion of a sfrag buffer (skip header)
    auto sfragPayload = [&](const std::vector<uint8_t>& data) -> std::pair<size_t, size_t> {
        if (data.size() < 12) return {0, 0};
        uint64_t magic = 0; std::memcpy(&magic, data.data(), 8);
        if (magic != STRUCT_MAGIC) return {0, data.size()};
        uint32_t hdrSize = 0; std::memcpy(&hdrSize, data.data() + 8, 4);
        size_t off = 12 + hdrSize;
        if (off > data.size()) return {0, 0};
        return {off, data.size() - off};
    };

    // Hex-encode bytes
    auto toHex = [](const std::vector<uint8_t>& b) -> std::string {
        static const char* hex = "0123456789abcdef";
        std::string out; out.reserve(b.size() * 2);
        for (uint8_t x : b) { out += hex[x >> 4]; out += hex[x & 0xF]; }
        return out;
    };

    if (search_columns.empty()) {
        return "{\"complete\":true,\"rows\":[]}";
    }

    std::string searchCol = search_columns[0];
    fs::path colDir = tableDir / searchCol;
    if (!fs::is_directory(colDir)) {
        return "{\"complete\":true,\"rows\":[]}";
    }

    // Find search column descriptor
    int searchValueSize = 4; // default INT
    bool isSearchFixed = true;
    bool isSearchIndexed = false;
    if (hasSchema) {
        for (const auto& col : td.columns) {
            if (col.name == searchCol) {
                switch (col.type) {
                    case ColumnType::BYTE:
                    case ColumnType::CHAR:       searchValueSize = 1; break;
                    case ColumnType::BOOLEAN:    searchValueSize = 1; break;
                    case ColumnType::INT:        searchValueSize = 4; break;
                    case ColumnType::LONG:
                    case ColumnType::REFERENCE:  searchValueSize = 8; break;
                    case ColumnType::DOUBLE:     searchValueSize = 8; break;
                    case ColumnType::TEXT:
                    case ColumnType::BYTE_ARRAY: isSearchFixed = false; break;
                }
                isSearchIndexed = col.indexed;
                break;
            }
        }
    }

    if (!isSearchFixed || value1.empty()) {
        return "{\"complete\":true,\"rows\":[]}";
    }

    // Collect all .sfrag fragment IDs in search column
    std::vector<long> candidateFragIds;
    for (const auto& entry : fs::directory_iterator(colDir)) {
        if (!entry.is_regular_file()) continue;
        std::string fn = entry.path().filename().string();
        if (fn.size() <= 6 || fn.substr(fn.size() - 6) != ".sfrag") continue;
        std::string numPart = fn.substr(0, fn.size() - 6);
        try {
            long fragId = std::stol(numPart);
            auto data = loadFile(entry.path());
            std::vector<uint8_t> fMin, fMax;
            if (!readMinMax(data, fMin, fMax)) continue;
            if (fragMatchOp(fMin, fMax)) candidateFragIds.push_back(fragId);
        } catch (...) {}
    }
    std::sort(candidateFragIds.begin(), candidateFragIds.end());

    // Entry size for fixed columns:
    // - non-indexed: [flag(1)][value(N)]
    // - indexed:     [flag(1)][rank_lo(1)][rank_hi(1)][value(N)]  (rank prefix = 2 bytes)
    int rankPrefixSize = isSearchIndexed ? 2 : 0;
    int entrySize = 1 + rankPrefixSize + searchValueSize;
    int valOff = 1 + rankPrefixSize; // offset from entry start to value bytes

    nlohmann::json rowsArr = nlohmann::json::array();

    for (long fragId : candidateFragIds) {
        fs::path sfragPath = colDir / (std::to_string(fragId) + ".sfrag");
        auto data = loadFile(sfragPath);
        if (data.empty()) continue;

        auto [payOff, payLen] = sfragPayload(data);
        if (payLen == 0) continue;

        int n = static_cast<int>(payLen / entrySize);

        // For indexed fixed-size columns, use binary search on the sorted value bytes
        int startRow = 0, endRow = n;
        if (isSearchIndexed && search_op == 2 /* CONTAINING */ && !value1.empty()) {
            // Binary search: find first row where enc >= value1
            int lo = 0, hi = n;
            while (lo < hi) {
                int mid = (lo + hi) / 2;
                size_t off = payOff + static_cast<size_t>(mid) * entrySize;
                if (off + static_cast<size_t>(entrySize) > data.size()) { hi = mid; break; }
                std::vector<uint8_t> enc(data.data() + off + valOff,
                                         data.data() + off + valOff + searchValueSize);
                if (compareUnsigned(enc, value1) < 0) lo = mid + 1;
                else hi = mid;
            }
            startRow = lo;
            // endRow: scan forward until enc > value1 (only matching CONTAINING)
            endRow = n; // will be cut short by matchOp check below
        }

        for (int row = startRow; row < endRow; row++) {
            size_t off = payOff + static_cast<size_t>(row) * entrySize;
            if (off + static_cast<size_t>(entrySize) > data.size()) break;
            uint8_t flag = data[off];
            if (isAbsent(flag)) continue; // NO_VALUE or NULL
            std::vector<uint8_t> enc(data.data() + off + valOff,
                                     data.data() + off + valOff + searchValueSize);
            // For indexed CONTAINING: once enc > value1, we're done
            if (isSearchIndexed && search_op == 2 && compareUnsigned(enc, value1) > 0) break;
            if (!matchOp(enc)) continue;

            // Match: build row result
            nlohmann::json rowObj;
            rowObj["fragmentId"] = fragId;
            rowObj["rowIndex"] = row;
            nlohmann::json cols = nlohmann::json::object();

            for (const std::string& rcol : result_columns) {
                fs::path rcolDir = tableDir / rcol;
                fs::path rSfrag = rcolDir / (std::to_string(fragId) + ".sfrag");
                if (!fs::exists(rSfrag)) continue;
                auto rdata = loadFile(rSfrag);
                if (rdata.empty()) continue;

                int rValueSize = searchValueSize; // default to same
                bool rIndexed = false;
                if (hasSchema) {
                    for (const auto& col : td.columns) {
                        if (col.name == rcol) {
                            switch (col.type) {
                                case ColumnType::BYTE:
                                case ColumnType::CHAR:
                                case ColumnType::BOOLEAN:    rValueSize = 1; break;
                                case ColumnType::INT:        rValueSize = 4; break;
                                case ColumnType::LONG:
                                case ColumnType::REFERENCE:  rValueSize = 8; break;
                                case ColumnType::DOUBLE:     rValueSize = 8; break;
                                default: rValueSize = 0; break;
                            }
                            rIndexed = col.indexed;
                            break;
                        }
                    }
                }
                if (rValueSize == 0) continue;

                auto [rPayOff, rPayLen] = sfragPayload(rdata);
                int rRankPrefix = rIndexed ? 2 : 0;
                int rEntrySize = 1 + rRankPrefix + rValueSize;
                int rValOff = 1 + rRankPrefix;
                size_t rOff = rPayOff + static_cast<size_t>(row) * rEntrySize;
                if (rOff + static_cast<size_t>(rEntrySize) > rdata.size()) continue;
                uint8_t rflag = rdata[rOff];
                if (isAbsent(rflag)) continue;
                std::vector<uint8_t> renc(rdata.data() + rOff + rValOff,
                                          rdata.data() + rOff + rValOff + rValueSize);
                cols[rcol] = toHex(renc);
            }

            rowObj["columns"] = cols;
            rowsArr.push_back(rowObj);
        }
    }

    nlohmann::json result;
    result["complete"] = true;
    result["rows"] = rowsArr;
    return result.dump();
}

} // namespace mdb
