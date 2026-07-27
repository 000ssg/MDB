package ssg.mdb.shmem;

/**
 * Defines the byte layout of the shared memory segment.
 *
 * <pre>
 * [0..255]  Control Header (256 bytes)
 *   +0  magic (8 bytes)          0x4D44425F5348454DL
 *   +8  version (4 bytes)        1
 *   +12 compressionMode (4 bytes) 0=SERVER_SIDE, 1=CLIENT_SIDE
 *   +16 rowsPerFragment (4 bytes)
 *   +20 commandSlots (4 bytes)
 *   +24 arenaSize (8 bytes)
 *   +32 arenaOffset (8 bytes)    offset to the data arena from segment start
 *
 * [256..256+slots*512-1]  Command Slot Array
 *   Each slot (512 bytes):
 *     +0  status (4 bytes)        0=FREE,1=PENDING,2=IN_PROGRESS,3=DONE,4=ERROR
 *     +4  commandType (4 bytes)   0=LOAD,1=SAVE,2=DELETE,3=EXISTS,4=SHUTDOWN
 *     +8  dataOffset (8 bytes)    offset into arena
 *     +16 dataSize (8 bytes)      bytes of data in arena
 *     +24 originalSize (8 bytes)  uncompressed size
 *     +32 errorCode (4 bytes)
 *     +36 resultBool (1 byte)
 *     +37 padding (3 bytes)
 *     +40 snapshot (64 bytes)     null-terminated UTF-8
 *     +104 namespace (64 bytes)
 *     +168 table (64 bytes)
 *     +232 column (64 bytes)
 *     +296 fragmentId (8 bytes)   LE int64 (was 4 bytes int32 in v2)
 *     +304 algorithm (4 bytes)    0=LZ4,1=SNAPPY,2=ZSTD
 *     +308 searchOp (4 bytes)     FragmentSearchOp ordinal
 *     +312 searchValue1Size (4 bytes)  byte length of value1 in arena
 *     +316 searchValue2Size (4 bytes)  byte length of value2 in arena
 *     +320 searchColumnsLen (4 bytes)  byte length of column name list in arena
 *     +324 txTarget (64 bytes)    target snapshot for COMMIT_TX
 *     +388 padding (124 bytes)    total=512
 *
 * [arenaOffset..]  Data Arena
 * </pre>
 */
public final class ShmemLayout {

    public static final long MAGIC = 0x4D44425F5348454DL;
    public static final int VERSION = 3;

    public static final int HEADER_MAGIC = 0;
    public static final int HEADER_VERSION = 8;
    public static final int HEADER_COMPRESSION_MODE = 12;
    public static final int HEADER_ROWS_PER_FRAGMENT = 16;
    public static final int HEADER_COMMAND_SLOTS = 20;
    public static final int HEADER_ARENA_SIZE = 24;
    public static final int HEADER_ARENA_OFFSET = 32;
    public static final int HEADER_TX_MODE = 40;              // int32: 0=NONE,1=CLIENT_SIDE,2=SERVER_SIDE (new in v2)
    public static final int HEADER_STRUCTURED_SUPPORT = 44;   // int32: 1=structured fragments supported (new in v3)
    public static final int HEADER_SIZE = 256;

    public static final int SLOT_SIZE = 512;
    public static final int SLOT_STATUS = 0;
    public static final int SLOT_COMMAND_TYPE = 4;
    public static final int SLOT_DATA_OFFSET = 8;
    public static final int SLOT_DATA_SIZE = 16;
    public static final int SLOT_ORIGINAL_SIZE = 24;
    public static final int SLOT_ERROR_CODE = 32;
    public static final int SLOT_RESULT_BOOL = 36;
    public static final int SLOT_SNAPSHOT = 40;
    public static final int SLOT_NAMESPACE = 104;
    public static final int SLOT_TABLE = 168;
    public static final int SLOT_COLUMN = 232;
    public static final int SLOT_FRAGMENT_ID = 296;           // 8 bytes LE int64
    public static final int SLOT_ALGORITHM = 304;
    public static final int SLOT_SEARCH_OP = 308;             // int32: FragmentSearchOp ordinal
    public static final int SLOT_SEARCH_VALUE1_SIZE = 312;    // int32: byte length of value1 in arena
    public static final int SLOT_SEARCH_VALUE2_SIZE = 316;    // int32: byte length of value2 in arena
    public static final int SLOT_SEARCH_COLUMNS_LEN = 320;    // int32: byte length of column name list in arena
    public static final int SLOT_TX_TARGET = 324;             // 64-byte string: target snapshot for COMMIT_TX

    public static final int STRING_FIELD_LEN = 64;

    public static final int STATUS_FREE = 0;
    public static final int STATUS_PENDING = 1;
    public static final int STATUS_IN_PROGRESS = 2;
    public static final int STATUS_DONE = 3;
    public static final int STATUS_ERROR = 4;

    public static final int CMD_LOAD = 0;
    public static final int CMD_SAVE = 1;
    public static final int CMD_DELETE = 2;
    public static final int CMD_EXISTS = 3;
    public static final int CMD_SHUTDOWN = 4;
    public static final int CMD_COMMIT_TX = 5;
    public static final int CMD_ROLLBACK_TX = 6;
    public static final int CMD_SEARCH_FRAGMENTS = 7;
    public static final int CMD_CAPABILITIES = 8;
    public static final int CMD_VALIDATE_TX = 9;
    public static final int CMD_SEARCH_POLL           = 10;  // poll async search result
    public static final int CMD_SEARCH_ROWS           = 11;  // row-level search with projection
    public static final int CMD_COMMIT_DELTA_TX       = 12;  // commit as delta snapshot
    public static final int CMD_MATERIALIZE_SNAPSHOT  = 13;  // materialize delta chain
    public static final int CMD_VACUUM                = 14;  // vacuum (compact) tables
    public static final int CMD_DROP_TABLE_DATA       = 15;  // truncate table data
    public static final int CMD_DROP_TABLE            = 16;  // drop table schema + data

    // ── Distributed extension commands (20–28) ────────────────────────────────
    // These are transmitted over a separate length-prefixed JSON-over-TCP frame
    // (DistributedProtocol), not the shmem slot format.
    public static final int CMD_PUSH_DELTA            = 20;  // remote → master: push delta snapshot
    public static final int CMD_COMMIT_DISTRIBUTED    = 21;  // master → remote: merged snapshot name
    public static final int CMD_PREPARE_TX            = 22;  // master → remotes: 2PC phase-1
    public static final int CMD_COMMIT_PREPARED       = 23;  // master → remotes: 2PC phase-2 commit
    public static final int CMD_ABORT_PREPARED        = 24;  // master → remotes: 2PC phase-2 abort
    public static final int CMD_VACUUM_NOTIFY         = 25;  // master → remotes: vacuum remapping
    public static final int CMD_NODE_READY            = 26;  // remote → master: announce readiness
    public static final int CMD_SYNC_SNAPSHOT         = 27;  // master → remote: current snapshot
    public static final int CMD_HEARTBEAT             = 28;  // bidirectional heartbeat
    public static final int CMD_SYNC_NOTIFY           = 29;  // master → remote: peer committed

    /** Slot field: search token string (for CMD_SEARCH_POLL), 64-byte UTF-8 string. */
    public static final int SLOT_SEARCH_TOKEN = 388;        // occupies part of padding

    /** Slot field: vacuum scope (int32). 0=TABLE,1=TABLES,2=NAMESPACE,3=DB */
    public static final int SLOT_VACUUM_SCOPE   = 396;      // int32
    /** Slot field: cascade delete flag (1 byte). */
    public static final int SLOT_CASCADE_DELETE = 400;      // 1 byte

    /** Capability bitmask bit 0: server supports structured fragments. */
    public static final int CAP_STRUCTURED = 0x01;
    /** Capability bitmask bit 1: server supports data types / schema validation. */
    public static final int CAP_DATA_TYPES = 0x02;

    /** Header field: 1 if server supports data type validation. */
    public static final int HEADER_DATA_TYPES_SUPPORT = 48;   // int32 (next after HEADER_STRUCTURED_SUPPORT=44)

    /** Magic value that prefixes structured fragment payloads. */
    public static final long STRUCT_MAGIC = 0x4642445F42444D53L; // "SMDB_FBD" LE

    public static final int TX_MODE_NONE = 0;
    public static final int TX_MODE_CLIENT = 1;
    public static final int TX_MODE_SERVER = 2;

    public static final int ALGO_LZ4 = 0;
    public static final int ALGO_SNAPPY = 1;
    public static final int ALGO_ZSTD = 2;

    private ShmemLayout() {}

    public static long slotOffset(int slotIndex) {
        return HEADER_SIZE + (long) slotIndex * SLOT_SIZE;
    }
}
