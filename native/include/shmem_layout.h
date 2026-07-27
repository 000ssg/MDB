#pragma once
#include <cstdint>
#include <cstddef>

namespace mdb::shmem {

static constexpr uint64_t MAGIC = 0x4D44425F5348454DULL;
static constexpr int VERSION = 3;

// Control Header offsets
static constexpr size_t HEADER_MAGIC              = 0;
static constexpr size_t HEADER_VERSION            = 8;
static constexpr size_t HEADER_COMPRESSION_MODE   = 12;
static constexpr size_t HEADER_ROWS_PER_FRAGMENT  = 16;
static constexpr size_t HEADER_COMMAND_SLOTS      = 20;
static constexpr size_t HEADER_ARENA_SIZE         = 24;
static constexpr size_t HEADER_ARENA_OFFSET       = 32;
static constexpr size_t HEADER_TX_MODE            = 40;   // int32: 0=NONE,1=CLIENT_SIDE,2=SERVER_SIDE (v2)
static constexpr size_t HEADER_STRUCTURED_SUPPORT = 44;   // int32: 1=structured fragments supported (v3)
static constexpr size_t HEADER_SIZE               = 256;

// Slot layout (512 bytes each)
//   +0   status (4)
//   +4   commandType (4)
//   +8   dataOffset (8)
//   +16  dataSize (8)
//   +24  originalSize (8)
//   +32  errorCode (4)
//   +36  resultBool (1) + padding (3)
//   +40  snapshot (64)
//   +104 namespace (64)
//   +168 table (64)
//   +232 column (64)
//   +296 fragmentId (8 bytes LE int64 — was 4 bytes int32 in v2)
//   +304 algorithm (4)
//   +308 searchOp (4)
//   +312 searchValue1Size (4)
//   +316 searchValue2Size (4)
//   +320 searchColumnsLen (4)
//   +324 txTarget (64)
//   +388 padding (124)   total=512
static constexpr size_t SLOT_SIZE             = 512;
static constexpr size_t SLOT_STATUS           = 0;
static constexpr size_t SLOT_COMMAND_TYPE     = 4;
static constexpr size_t SLOT_DATA_OFFSET      = 8;
static constexpr size_t SLOT_DATA_SIZE        = 16;
static constexpr size_t SLOT_ORIGINAL_SIZE    = 24;
static constexpr size_t SLOT_ERROR_CODE       = 32;
static constexpr size_t SLOT_RESULT_BOOL      = 36;
static constexpr size_t SLOT_SNAPSHOT         = 40;
static constexpr size_t SLOT_NAMESPACE        = 104;
static constexpr size_t SLOT_TABLE            = 168;
static constexpr size_t SLOT_COLUMN           = 232;
static constexpr size_t SLOT_FRAGMENT_ID      = 296;   // 8 bytes LE int64
static constexpr size_t SLOT_ALGORITHM        = 304;
static constexpr size_t SLOT_SEARCH_OP        = 308;   // int32: FragmentSearchOp ordinal
static constexpr size_t SLOT_SEARCH_VALUE1_SIZE = 312; // int32
static constexpr size_t SLOT_SEARCH_VALUE2_SIZE = 316; // int32
static constexpr size_t SLOT_SEARCH_COLUMNS_LEN = 320; // int32
static constexpr size_t SLOT_TX_TARGET        = 324;   // 64-byte string
static constexpr size_t STRING_FIELD_LEN      = 64;

// Command types
static constexpr int CMD_LOAD              = 0;
static constexpr int CMD_SAVE              = 1;
static constexpr int CMD_DELETE            = 2;
static constexpr int CMD_EXISTS            = 3;
static constexpr int CMD_SHUTDOWN          = 4;
static constexpr int CMD_COMMIT_TX         = 5;
static constexpr int CMD_ROLLBACK_TX       = 6;
static constexpr int CMD_SEARCH_FRAGMENTS  = 7;
static constexpr int CMD_CAPABILITIES      = 8;
static constexpr int CMD_VALIDATE_TX       = 9;
static constexpr int CMD_SEARCH_POLL          = 10;  // poll async search result
static constexpr int CMD_SEARCH_ROWS          = 11;  // row-level search with projection
static constexpr int CMD_COMMIT_DELTA_TX      = 12;  // commit as delta snapshot
static constexpr int CMD_MATERIALIZE_SNAPSHOT = 13;  // materialize delta chain
static constexpr int CMD_VACUUM               = 14;  // vacuum (compact) tables
static constexpr int CMD_DROP_TABLE_DATA      = 15;  // truncate table data
static constexpr int CMD_DROP_TABLE           = 16;  // drop table schema + data

// Slot field: search token string for CMD_SEARCH_POLL (64 bytes at offset 388)
static constexpr size_t SLOT_SEARCH_TOKEN = 388;

// Slot field: vacuum scope int32 (0=TABLE,1=TABLES,2=NAMESPACE,3=DB)
static constexpr size_t SLOT_VACUUM_SCOPE   = 396;
// Slot field: cascade delete flag (1 byte)
static constexpr size_t SLOT_CASCADE_DELETE = 400;

// Capability bitmask
static constexpr int CAP_STRUCTURED        = 0x01;
static constexpr int CAP_DATA_TYPES        = 0x02;
static constexpr int CAP_PARTIAL_FRAGMENT  = 0x04;  // server can accept/merge .pfrag saves

// Header: data type support flag
static constexpr size_t HEADER_DATA_TYPES_SUPPORT = 48;  // int32: 1=supported

// Structured fragment magic: "SMDB_FBD" as LE int64
static constexpr uint64_t STRUCT_MAGIC = 0x4642445F42444D53ULL;

inline size_t slotOffset(int idx) { return HEADER_SIZE + static_cast<size_t>(idx) * SLOT_SIZE; }

} // namespace mdb::shmem
