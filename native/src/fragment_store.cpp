#include "fragment_store.h"
#include "fragment_flags.h"
#include "shmem_layout.h"
#include <fstream>
#include <filesystem>
#include <mutex>
#include <shared_mutex>
#include <unordered_map>
#include <memory>
#include <stdexcept>
#include <algorithm>
#include <cstring>
#include <set>
#include <iostream>

namespace mdb {
namespace fs = std::filesystem;
using namespace shmem;

static std::mutex g_lockMapMutex;
static std::unordered_map<std::string, std::unique_ptr<std::shared_mutex>> g_fileLocks;

std::shared_mutex& FileFragmentStore::getLock(const std::string& path) {
    std::lock_guard<std::mutex> g(g_lockMapMutex);
    auto& ptr = g_fileLocks[path];
    if (!ptr) ptr = std::make_unique<std::shared_mutex>();
    return *ptr;
}

FileFragmentStore::FileFragmentStore(std::string basePath) : basePath_(std::move(basePath)) {}

std::string FileFragmentStore::resolveFilePath(const FragmentPath& path, bool sfrag) const {
    std::string snap = path.snapshot.empty() ? "_live" : path.snapshot;
    return basePath_ + "/" + snap + "/" + path.ns + "/" + path.table + "/"
           + path.column + "/" + std::to_string(path.fragmentId) + (sfrag ? ".sfrag" : ".frag");
}

// Detect if data begins with STRUCT_MAGIC
static bool isStructured(const uint8_t* data, size_t len) {
    if (len < 8) return false;
    uint64_t magic;
    std::memcpy(&magic, data, 8);
    return magic == STRUCT_MAGIC;
}

int FileFragmentStore::save(const FragmentPath& path, const uint8_t* data, size_t dataLen) {
    // Handle .pfrag: merge partial into existing full fragment, then save as .sfrag
    if (isPartialFragment(data, dataLen)) {
        PartialFragmentHeader ph;
        size_t dataOffset = 0;
        if (!parsePartialHeader(data, dataLen, ph, dataOffset)) {
            std::cerr << "[fragment_store] Failed to parse partial fragment header\n";
            return -5;
        }
        const uint8_t* partialColData = data + dataOffset;
        size_t partialColLen = (dataLen > dataOffset) ? (dataLen - dataOffset) : 0;

        // Load existing full fragment (used as base for merge)
        std::vector<uint8_t> existingFull = load(path);

        // We need a ColumnDescriptor to determine entry size; build a minimal one
        // based on what we can infer. For a full merge we use the raw column data.
        // Use a LONG descriptor as safe default (8-byte fixed values).
        ColumnDescriptor cd;
        cd.type = ColumnType::LONG;

        // Extract existing column data (strip sfrag header if present)
        std::vector<uint8_t> existingColData;
        size_t existingColOffset = 0;
        if (existingFull.size() >= 12) {
            uint64_t magic;
            std::memcpy(&magic, existingFull.data(), 8);
            if (magic == STRUCT_MAGIC) {
                uint32_t hdrSize;
                std::memcpy(&hdrSize, existingFull.data() + 8, 4);
                existingColOffset = 12 + hdrSize;
            }
        }
        if (existingColOffset < existingFull.size()) {
            existingColData.assign(existingFull.begin() + existingColOffset, existingFull.end());
        }

        auto mergedColData = mergePartialIntoFull(ph, partialColData, partialColLen,
                                                   existingColData, cd);

        // Rebuild .sfrag: preserve original header if present, otherwise build minimal one
        std::vector<uint8_t> toWrite;
        if (existingColOffset > 0) {
            // Re-use the existing header bytes
            toWrite.resize(existingColOffset + mergedColData.size());
            std::memcpy(toWrite.data(), existingFull.data(), existingColOffset);
            std::memcpy(toWrite.data() + existingColOffset,
                        mergedColData.data(), mergedColData.size());
        } else {
            // No existing header — write raw merged column data as plain .sfrag
            // Build a minimal STRUCT_MAGIC header
            // header_size covers: min(4+0) + max(4+0) + counts(5*8) + state(4) + lastChange(8)
            // + rowFlags(4+0) + nextRowIndex(8) = 4+4+40+4+8+4+8 = 72
            constexpr uint32_t kHdrSize = 72;
            toWrite.resize(12 + kHdrSize + mergedColData.size(), 0);
            uint64_t magic = STRUCT_MAGIC;
            std::memcpy(toWrite.data(), &magic, 8);
            uint32_t hs = kHdrSize;
            std::memcpy(toWrite.data() + 8, &hs, 4);
            // state at offset 12 + 4+4+40 = 12+48 = 60
            int32_t state = ph.state;
            std::memcpy(toWrite.data() + 12 + 48, &state, 4);
            // lastChangeMs at offset 12+48+4 = 64
            std::memcpy(toWrite.data() + 64, &ph.lastChangeMs, 8);
            // merged col data
            std::memcpy(toWrite.data() + 12 + kHdrSize,
                        mergedColData.data(), mergedColData.size());
        }

        // Save as .sfrag
        std::string filePath = resolveFilePath(path, true);
        fs::path p(filePath);
        std::error_code ec;
        fs::create_directories(p.parent_path(), ec);
        if (ec) return -1;
        std::unique_lock<std::shared_mutex> lock(getLock(filePath));
        std::string tmpPath = filePath + ".tmp";
        std::ofstream out(tmpPath, std::ios::binary | std::ios::trunc);
        if (!out) return -2;
        out.write(reinterpret_cast<const char*>(toWrite.data()),
                  static_cast<std::streamsize>(toWrite.size()));
        if (!out) return -3;
        out.close();
        std::error_code ec2;
        fs::rename(tmpPath, filePath, ec2);
        return ec2 ? -4 : 0;
    }

    bool structured = isStructured(data, dataLen);
    std::string filePath = resolveFilePath(path, structured);
    fs::path p(filePath);
    std::error_code ec;
    fs::create_directories(p.parent_path(), ec);
    if (ec) return -1;
    std::unique_lock<std::shared_mutex> lock(getLock(filePath));
    // Write atomically via tmp file
    std::string tmpPath = filePath + ".tmp";
    std::ofstream out(tmpPath, std::ios::binary | std::ios::trunc);
    if (!out) return -2;
    out.write(reinterpret_cast<const char*>(data), static_cast<std::streamsize>(dataLen));
    if (!out) return -3;
    out.close();
    std::error_code ec2;
    fs::rename(tmpPath, filePath, ec2);
    return ec2 ? -4 : 0;
}

std::vector<uint8_t> FileFragmentStore::load(const FragmentPath& path) {
    // Try .sfrag first, then .frag
    for (bool sfrag : {true, false}) {
        std::string filePath = resolveFilePath(path, sfrag);
        std::shared_lock<std::shared_mutex> lock(getLock(filePath));
        std::ifstream in(filePath, std::ios::binary | std::ios::ate);
        if (!in) continue;
        auto size = in.tellg();
        in.seekg(0);
        std::vector<uint8_t> buf(static_cast<size_t>(size));
        in.read(reinterpret_cast<char*>(buf.data()), size);
        return buf;
    }
    return {};
}

int FileFragmentStore::remove(const FragmentPath& path) {
    // Remove both .sfrag and .frag
    int rc = 0;
    for (bool sfrag : {true, false}) {
        std::string filePath = resolveFilePath(path, sfrag);
        std::unique_lock<std::shared_mutex> lock(getLock(filePath));
        std::error_code ec;
        fs::remove(filePath, ec);
        if (ec && fs::exists(filePath)) rc = -1;
    }
    return rc;
}

bool FileFragmentStore::exists(const FragmentPath& path) {
    return fs::exists(resolveFilePath(path, true)) || fs::exists(resolveFilePath(path, false));
}

// ── Structured search helpers ────────────────────────────────────────────────

// Compare two byte arrays lexicographically
static int byteCompare(const std::vector<uint8_t>& a, const std::vector<uint8_t>& b) {
    size_t minLen = std::min(a.size(), b.size());
    int c = std::memcmp(a.data(), b.data(), minLen);
    if (c != 0) return c;
    if (a.size() < b.size()) return -1;
    if (a.size() > b.size()) return  1;
    return 0;
}

static bool matchOp(FragmentSearchOp op,
                    const std::vector<uint8_t>& fMin,
                    const std::vector<uint8_t>& fMax,
                    const std::vector<uint8_t>& v1,
                    const std::vector<uint8_t>& v2) {
    switch (op) {
        case FragmentSearchOp::BELOW:
            return byteCompare(fMax, v1) < 0;
        case FragmentSearchOp::BELOW_OR_EQUAL:
            return byteCompare(fMax, v1) <= 0;
        case FragmentSearchOp::CONTAINING:
            return byteCompare(fMin, v1) <= 0 && byteCompare(v1, fMax) <= 0;
        case FragmentSearchOp::IN_RANGE:
            // overlap: fMin <= v2 && v1 <= fMax
            return byteCompare(fMin, v2) <= 0 && byteCompare(v1, fMax) <= 0;
        case FragmentSearchOp::ABOVE_OR_EQUAL:
            return byteCompare(fMin, v1) >= 0;
        case FragmentSearchOp::ABOVE:
            return byteCompare(fMin, v1) > 0;
        case FragmentSearchOp::OUT_OF_RANGE:
            // NOT IN_RANGE
            return !(byteCompare(fMin, v2) <= 0 && byteCompare(v1, fMax) <= 0);
        default:
            return false;
    }
}

bool FileFragmentStore::readMinMax(const std::string& filePath,
                                    std::vector<uint8_t>& minOut,
                                    std::vector<uint8_t>& maxOut) {
    std::ifstream in(filePath, std::ios::binary);
    if (!in) return false;

    // Read magic (8) + headerSize (4)
    uint8_t prefix[12];
    in.read(reinterpret_cast<char*>(prefix), 12);
    if (!in || in.gcount() < 12) return false;

    uint64_t magic;
    std::memcpy(&magic, prefix, 8);
    if (magic != STRUCT_MAGIC) return false;

    uint32_t headerSize;
    std::memcpy(&headerSize, prefix + 8, 4);
    std::vector<uint8_t> hdr(headerSize);
    in.read(reinterpret_cast<char*>(hdr.data()), headerSize);
    if (!in || (size_t)in.gcount() < headerSize) return false;

    // min_size
    uint32_t minSize;
    std::memcpy(&minSize, hdr.data(), 4);
    if (4 + minSize > headerSize) return false;
    minOut.assign(hdr.data() + 4, hdr.data() + 4 + minSize);

    // max_size
    if (4 + minSize + 4 > headerSize) return false;
    uint32_t maxSize;
    std::memcpy(&maxSize, hdr.data() + 4 + minSize, 4);
    if (4 + minSize + 4 + maxSize > headerSize) return false;
    maxOut.assign(hdr.data() + 4 + minSize + 4, hdr.data() + 4 + minSize + 4 + maxSize);

    return true;
}

std::vector<int64_t> FileFragmentStore::searchColumn(
        const std::string& colDir,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2) {
    std::vector<int64_t> result;
    std::error_code ec;
    if (!fs::exists(colDir, ec)) return result;
    for (auto& entry : fs::directory_iterator(colDir, ec)) {
        if (!entry.is_regular_file()) continue;
        auto fname = entry.path().filename().string();
        if (fname.size() < 7) continue; // ".sfrag" = 6 chars + at least one digit
        if (fname.substr(fname.size() - 6) != ".sfrag") continue;
        try {
            int64_t fragId = std::stoll(fname.substr(0, fname.size() - 6));
            std::vector<uint8_t> fMin, fMax;
            if (readMinMax(entry.path().string(), fMin, fMax)) {
                if (matchOp(op, fMin, fMax, value1, value2)) {
                    result.push_back(fragId);
                }
            }
        } catch (...) {}
    }
    return result;
}

std::vector<int64_t> FileFragmentStore::searchFragments(
        const std::string& snapshot,
        const std::string& ns,
        const std::string& table,
        const std::vector<std::string>& columns,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2) {
    if (columns.empty()) return {};

    std::string snap = snapshot.empty() ? "_live" : snapshot;
    std::string tableDir = basePath_ + "/" + snap + "/" + ns + "/" + table;

    // Find candidates for first column
    std::string colDir0 = tableDir + "/" + columns[0];
    std::vector<int64_t> candidates = searchColumn(colDir0, op, value1, value2);

    // Intersect with subsequent columns
    for (size_t ci = 1; ci < columns.size(); ci++) {
        std::string colDir = tableDir + "/" + columns[ci];
        std::vector<int64_t> colResult = searchColumn(colDir, op, value1, value2);
        std::set<int64_t> colSet(colResult.begin(), colResult.end());
        std::vector<int64_t> intersection;
        for (int64_t id : candidates) {
            if (colSet.count(id)) intersection.push_back(id);
        }
        candidates = std::move(intersection);
    }

    std::sort(candidates.begin(), candidates.end());
    return candidates;
}

// ── Partial fragment helpers ──────────────────────────────────────────────────

bool parsePartialHeader(const uint8_t* data, size_t len,
                        PartialFragmentHeader& out, size_t& dataOffset) {
    if (len < 8) return false;
    uint64_t magic;
    std::memcpy(&magic, data, 8);
    if (magic != PFRAG_MAGIC) return false;

    if (len < 12) return false;
    uint32_t hdrSize;
    std::memcpy(&hdrSize, data + 8, 4);
    if (12 + (size_t)hdrSize > len) return false;

    const uint8_t* h = data + 12;
    size_t hOff = 0;

    // full_row_count (8)
    if (hOff + 8 > hdrSize) return false;
    std::memcpy(&out.fullRowCount, h + hOff, 8); hOff += 8;

    // partial_count (8)
    if (hOff + 8 > hdrSize) return false;
    std::memcpy(&out.partialCount, h + hOff, 8); hOff += 8;

    // state (4)
    if (hOff + 4 > hdrSize) return false;
    std::memcpy(&out.state, h + hOff, 4); hOff += 4;

    // last_change_ms (8)
    if (hOff + 8 > hdrSize) return false;
    std::memcpy(&out.lastChangeMs, h + hOff, 8); hOff += 8;

    // row_index_size (4) + row_index (partialCount * 4)
    if (hOff + 4 > hdrSize) return false;
    uint32_t rowIndexSize;
    std::memcpy(&rowIndexSize, h + hOff, 4); hOff += 4;
    if ((int64_t)rowIndexSize != out.partialCount * 4) return false;
    if (hOff + rowIndexSize > hdrSize) return false;
    out.rowIndex.resize(out.partialCount);
    std::memcpy(out.rowIndex.data(), h + hOff, rowIndexSize);
    hOff += rowIndexSize;

    // row_flags_size (4) + row_flags
    if (hOff + 4 > hdrSize) return false;
    uint32_t rowFlagsSize;
    std::memcpy(&rowFlagsSize, h + hOff, 4); hOff += 4;
    if (hOff + rowFlagsSize > hdrSize) return false;
    out.rowFlags.assign(h + hOff, h + hOff + rowFlagsSize);
    hOff += rowFlagsSize;

    dataOffset = 12 + hdrSize;
    return true;
}

std::vector<uint8_t> mergePartialIntoFull(
        const PartialFragmentHeader& ph,
        const uint8_t* partialData, size_t partialDataLen,
        const std::vector<uint8_t>& fullData,
        const ColumnDescriptor& cd) {
    // Determine entry size for fixed-width columns
    // For variable-width (TEXT, BYTE_ARRAY) we do a simpler byte-copy approach
    // treating each partial entry as an opaque blob matched positionally.

    // Fixed entry size: 1 (flag) + valueBytes
    int valueBytes = 0;
    bool fixedWidth = true;
    switch (cd.type) {
        case ColumnType::BOOLEAN: valueBytes = 1; break;
        case ColumnType::BYTE:    valueBytes = 1; break;
        case ColumnType::CHAR:    valueBytes = 2; break;
        case ColumnType::INT:     valueBytes = 4; break;
        case ColumnType::LONG:
        case ColumnType::DOUBLE:
        case ColumnType::REFERENCE: valueBytes = 8; break;
        default: fixedWidth = false; break; // TEXT, BYTE_ARRAY — variable
    }

    if (fixedWidth) {
        int entrySize = 1 + valueBytes;
        size_t fullRowCount = (size_t)ph.fullRowCount;

        // Build output: start from full data, overwrite partial rows
        std::vector<uint8_t> result(fullRowCount * (size_t)entrySize, 0);

        // Copy existing full data in
        if (!fullData.empty()) {
            size_t copyLen = std::min(fullData.size(), result.size());
            std::memcpy(result.data(), fullData.data(), copyLen);
        }

        // Overwrite rows from partial
        size_t partialEntrySize = (size_t)entrySize; // same layout
        for (int64_t pi = 0; pi < ph.partialCount; pi++) {
            int32_t rowIdx = ph.rowIndex[(size_t)pi];
            if (rowIdx < 0 || (size_t)rowIdx >= fullRowCount) continue;
            size_t srcOff = (size_t)pi * partialEntrySize;
            if (srcOff + partialEntrySize > partialDataLen) break;
            size_t dstOff = (size_t)rowIdx * (size_t)entrySize;
            std::memcpy(result.data() + dstOff, partialData + srcOff, partialEntrySize);
        }
        return result;
    } else {
        // Variable-width: the partial data contains concatenated variable entries.
        // We need to parse them and re-splice into the full data.
        // Format for TEXT/BYTE_ARRAY: [flag(1)][len(4)][bytes(len)] per entry.
        // Parse full data into per-row entries first.
        struct VarEntry { uint8_t flag; std::vector<uint8_t> bytes; };
        auto parseVar = [](const uint8_t* d, size_t n, int64_t count) {
            std::vector<VarEntry> rows((size_t)count);
            size_t off = 0;
            for (int64_t i = 0; i < count && off < n; i++) {
                rows[(size_t)i].flag = d[off++];
                if (off + 4 > n) break;
                uint32_t blen; std::memcpy(&blen, d + off, 4); off += 4;
                if (off + blen > n) break;
                rows[(size_t)i].bytes.assign(d + off, d + off + blen);
                off += blen;
            }
            return rows;
        };

        auto fullRows = parseVar(fullData.data(), fullData.size(), ph.fullRowCount);
        auto partialRows = parseVar(partialData, partialDataLen, ph.partialCount);

        // Overwrite selected rows
        for (int64_t pi = 0; pi < ph.partialCount; pi++) {
            int32_t rowIdx = ph.rowIndex[(size_t)pi];
            if (rowIdx < 0 || (size_t)rowIdx >= fullRows.size()) continue;
            if ((size_t)pi < partialRows.size()) {
                fullRows[(size_t)rowIdx] = partialRows[(size_t)pi];
            }
        }

        // Serialize back
        std::vector<uint8_t> result;
        for (auto& r : fullRows) {
            result.push_back(r.flag);
            uint32_t blen = (uint32_t)r.bytes.size();
            result.resize(result.size() + 4);
            std::memcpy(result.data() + result.size() - 4, &blen, 4);
            result.insert(result.end(), r.bytes.begin(), r.bytes.end());
        }
        return result;
    }
}

} // namespace mdb
