#pragma once
#include <cstdint>
#include <string>

namespace mdb {

enum class CompressionMode : int {
    SERVER_SIDE = 0,
    CLIENT_SIDE = 1
};

enum class Algorithm : int {
    LZ4    = 0,
    SNAPPY = 1,
    ZSTD   = 2
};

enum class CommandType : int {
    LOAD                 = 0,
    SAVE                 = 1,
    DELETE               = 2,
    EXISTS               = 3,
    SHUTDOWN             = 4,
    COMMIT_TX            = 5,
    ROLLBACK_TX          = 6,
    SEARCH_FRAGMENTS     = 7,
    CAPABILITIES         = 8,
    VALIDATE_TX          = 9,
    SEARCH_POLL          = 10,
    SEARCH_ROWS          = 11,
    COMMIT_DELTA_TX      = 12,
    MATERIALIZE_SNAPSHOT = 13,
    VACUUM               = 14,
    DROP_TABLE_DATA      = 15,
    DROP_TABLE           = 16
};

// Distributed coordination commands — handled only on coordPort (DistributedServer).
// SocketServer and ShmemServer return error 99 (DISTRIBUTED_COMMANDS_USE_COORD_PORT)
// for these command codes.
static constexpr int CMD_PUSH_DELTA          = 20;
static constexpr int CMD_COMMIT_DISTRIBUTED  = 21;
static constexpr int CMD_PREPARE_TX          = 22;
static constexpr int CMD_COMMIT_PREPARED     = 23;
static constexpr int CMD_ABORT_PREPARED      = 24;
static constexpr int CMD_VACUUM_NOTIFY       = 25;
static constexpr int CMD_NODE_READY          = 26;
static constexpr int CMD_SYNC_SNAPSHOT       = 27;
static constexpr int CMD_HEARTBEAT_DIST      = 28;
static constexpr int CMD_SYNC_NOTIFY         = 29;

enum class FragmentSearchOp : int {
    BELOW          = 0,
    BELOW_OR_EQUAL = 1,
    CONTAINING     = 2,
    IN_RANGE       = 3,
    ABOVE_OR_EQUAL = 4,
    ABOVE          = 5,
    OUT_OF_RANGE   = 6
};

enum class TransactionMode : int {
    NONE        = 0,
    CLIENT_SIDE = 1,
    SERVER_SIDE = 2
};

enum class SlotStatus : int {
    FREE        = 0,
    PENDING     = 1,
    IN_PROGRESS = 2,
    DONE        = 3,
    ERROR       = 4
};

struct FragmentPath {
    std::string snapshot;
    std::string ns;
    std::string table;
    std::string column;
    int64_t     fragmentId;
};

} // namespace mdb
