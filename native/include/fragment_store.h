#pragma once
#include "mdb_types.h"
#include "column_descriptor.h"
#include <vector>
#include <string>
#include <shared_mutex>
#include <cstdint>
#include <cstring>

namespace mdb {

// ── sfrag header helpers ─────────────────────────────────────────────────────

/**
 * Returns nextRowIndex from .sfrag header bytes, or 0 if not present.
 * nextRowIndex is the last 8 bytes of the header region (offset 12+hdrSize-8).
 */
inline int64_t readNextRowIndex(const uint8_t* sfragData, size_t dataLen) {
    if (dataLen < 12) return 0;
    uint32_t hdrSize;
    std::memcpy(&hdrSize, sfragData + 8, 4);
    if (hdrSize < 8) return 0;
    size_t niOffset = 12 + hdrSize - 8;
    if (niOffset + 8 > dataLen) return 0;
    int64_t v;
    std::memcpy(&v, sfragData + niOffset, 8);
    return v;
}

// ── Partial fragment header ──────────────────────────────────────────────────

/**
 * Parsed header from a .pfrag file.
 */
struct PartialFragmentHeader {
    int64_t fullRowCount = 0;   ///< total rows in the corresponding full fragment
    int64_t partialCount = 0;   ///< number of entries in this partial fragment
    int32_t state        = 0;   ///< fragment state (0=NEW, 1=PARTIAL, 2=DELETED)
    int64_t lastChangeMs = 0;   ///< last change timestamp (ms)
    std::vector<int32_t> rowIndex; ///< row indices (size == partialCount)
    std::vector<uint8_t> rowFlags; ///< nibble-packed flags (size == ceil(partialCount/2))
};

/**
 * Parse a .pfrag header. Returns false if data does not start with PFRAG_MAGIC
 * or the header is truncated.
 * On success, dataOffset is set to the byte offset where column data begins.
 */
bool parsePartialHeader(const uint8_t* data, size_t len,
                        PartialFragmentHeader& out, size_t& dataOffset);

/**
 * Merge partial fragment column data into an existing full fragment byte array.
 * fullData may be empty (treated as all-NO_VALUE with fullRowCount rows).
 * Returns the merged full .sfrag bytes (without structured header — raw column data).
 * The caller is responsible for prepending or preserving the .sfrag header.
 */
std::vector<uint8_t> mergePartialIntoFull(
    const PartialFragmentHeader& ph,
    const uint8_t* partialData, size_t partialDataLen,
    const std::vector<uint8_t>& fullData,
    const ColumnDescriptor& cd);

/**
 * Abstract fragment store interface.
 * Implementations: FileFragmentStore, CachingFragmentStore.
 */
class FragmentStore {
public:
    virtual ~FragmentStore() = default;

    /**
     * Save data to a fragment, creating parent directories as needed.
     * If data begins with STRUCT_MAGIC the store writes a .sfrag file;
     * otherwise a .frag file.
     * @return 0 on success, non-zero on error
     */
    virtual int save(const FragmentPath& path, const uint8_t* data, size_t dataLen) = 0;

    /**
     * Load a fragment. Tries .sfrag first, then .frag. Returns empty vector if not found.
     */
    virtual std::vector<uint8_t> load(const FragmentPath& path) = 0;

    /** Delete a fragment — removes both .sfrag and .frag if present. Returns 0 on success. */
    virtual int remove(const FragmentPath& path) = 0;

    /** Returns true if fragment exists (either .sfrag or .frag). */
    virtual bool exists(const FragmentPath& path) = 0;

    /**
     * Search structured fragments for matching IDs.
     * Default: returns empty vector (not supported).
     */
    virtual std::vector<int64_t> searchFragments(
        const std::string& snapshot,
        const std::string& ns,
        const std::string& table,
        const std::vector<std::string>& columns,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2) {
        return {};
    }
};

/**
 * File-backed fragment store. Builds paths as:
 *   basePath/<snapshot>/<namespace>/<table>/<column>/<fragmentId>.sfrag  (structured)
 *   basePath/<snapshot>/<namespace>/<table>/<column>/<fragmentId>.frag   (plain)
 * The snapshot component is "_live" when snapshot is empty.
 */
class FileFragmentStore : public FragmentStore {
public:
    explicit FileFragmentStore(std::string basePath);

    int save(const FragmentPath& path, const uint8_t* data, size_t dataLen) override;
    std::vector<uint8_t> load(const FragmentPath& path) override;
    int remove(const FragmentPath& path) override;
    bool exists(const FragmentPath& path) override;

    std::vector<int64_t> searchFragments(
        const std::string& snapshot,
        const std::string& ns,
        const std::string& table,
        const std::vector<std::string>& columns,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2) override;

    std::string resolveFilePath(const FragmentPath& path, bool sfrag = false) const;

private:
    std::string basePath_;

    static std::shared_mutex& getLock(const std::string& path);

    // Scan one column directory for .sfrag files matching the search op
    std::vector<int64_t> searchColumn(
        const std::string& colDir,
        FragmentSearchOp op,
        const std::vector<uint8_t>& value1,
        const std::vector<uint8_t>& value2);

    // Read just the min/max from a .sfrag file header; returns false if not structured
    bool readMinMax(const std::string& filePath,
                    std::vector<uint8_t>& minOut,
                    std::vector<uint8_t>& maxOut);
};

} // namespace mdb
