#pragma once
#include <cstdint>
#include <cstddef>
#include <cstring>

namespace mdb {

/**
 * Per-entry byte flag layout (column data files).
 *
 * Byte layout:
 *   bit 7     : modified flag (1 = row was modified in this transaction)
 *   bits 6-3  : reserved (always 0)
 *   bits 2-0  : value state enum
 *
 * Value state enum:
 *   0 = NO_VALUE   — no value present; data bytes are zeroed
 *   1 = NULL       — explicitly null; data bytes are zeroed
 *   2 = DEFAULT    — use column's default value from schema; data bytes are zeroed
 *   3 = HAS_VALUE  — actual value is stored in the data bytes
 *
 * Zeroing rule: at init and at commit-merge time, data bytes for NO_VALUE/NULL/DEFAULT
 * entries must be filled with 0x00.  At read time, always check the value-state and
 * return zero-filled data (or the schema default) if state != HAS_VALUE.
 */

static constexpr uint8_t FLAG_NO_VALUE  = 0;   ///< value state: absent
static constexpr uint8_t FLAG_NULL      = 1;   ///< value state: explicit null
static constexpr uint8_t FLAG_DEFAULT   = 2;   ///< value state: use schema default
static constexpr uint8_t FLAG_HAS_VALUE = 3;   ///< value state: stored in data bytes
static constexpr uint8_t MODIFIED_BIT   = 0x80; ///< bit 7: modified in this transaction

/** Extract the value-state bits (2-0) from a flag byte. */
inline uint8_t valueState(uint8_t flag) { return flag & 0x07u; }

/** Return true if the modified bit (bit 7) is set. */
inline bool isModified(uint8_t flag) { return (flag & MODIFIED_BIT) != 0; }

/** Compose a flag byte from a value-state and a modified indicator. */
inline uint8_t makeFlag(uint8_t state, bool modified) {
    return (state & 0x07u) | (modified ? MODIFIED_BIT : 0u);
}

/** Return true if the entry has no value (state is NO_VALUE or NULL). */
inline bool isAbsent(uint8_t flag) {
    uint8_t s = valueState(flag);
    return s == FLAG_NO_VALUE || s == FLAG_NULL;
}

// ── Partial fragment constants ────────────────────────────────────────────────

/**
 * Magic number for .pfrag files — "PFRAGMDB" in big-endian ASCII.
 * Must match Java PartialFragmentPayload.PFRAG_MAGIC = 0x50465241474D4442L.
 */
static constexpr uint64_t PFRAG_MAGIC = 0x50465241474D4442ULL;

/** Threshold: prefer partial fragment when modified rows < 25% of total. */
static constexpr double PARTIAL_THRESHOLD = 0.25;

/** File extension for partial fragments. */
static constexpr const char* PFRAG_EXT = ".pfrag";

/** Returns true if the given data starts with PFRAG_MAGIC. */
inline bool isPartialFragment(const uint8_t* data, size_t len) {
    if (len < 8) return false;
    uint64_t magic;
    std::memcpy(&magic, data, 8);
    return magic == PFRAG_MAGIC;
}

} // namespace mdb
