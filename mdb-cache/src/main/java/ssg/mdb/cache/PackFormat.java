package ssg.mdb.cache;

/**
 * Binary layout of .pack files.
 *
 * <p>Entry layout (v2: fragmentId is 8-byte LE int64):
 * <pre>
 *   [0  .. 63]  snapshot     (64 bytes, null-padded UTF-8)
 *   [64 .. 95]  namespace    (32 bytes)
 *   [96 ..127]  table        (32 bytes)
 *   [128..159]  column       (32 bytes)
 *   [160..167]  fragmentId   (8 bytes LE int64)
 *   [168..175]  dataOffset   (8 bytes LE int64)
 *   [176..183]  dataSize     (8 bytes LE int64)
 *   [184..191]  origSize     (8 bytes LE int64)
 *   [192..195]  algorithm    (4 bytes LE int32)
 *   [196]       compressed   (1 byte 0/1)
 *   [197..199]  padding      (3 bytes)
 *   total = 200 bytes
 * </pre>
 */
public final class PackFormat {
    public static final long MAGIC       = 0x4D44425F5041434BL; // "MDB_PACK"
    public static final int  VERSION     = 2;
    public static final int  HEADER_SIZE = 16; // magic(8) + version(4) + count(4)
    public static final int  ENTRY_SIZE  = 200;

    // Entry layout (offsets from entry start):
    public static final int ENTRY_SNAPSHOT    = 0;   // 64 bytes
    public static final int ENTRY_NAMESPACE   = 64;  // 32 bytes
    public static final int ENTRY_TABLE       = 96;  // 32 bytes
    public static final int ENTRY_COLUMN      = 128; // 32 bytes
    public static final int ENTRY_FRAGMENT_ID = 160; // 8 bytes LE int64 (was 4 bytes int32 in v1)
    public static final int ENTRY_DATA_OFFSET = 168; // 8 bytes
    public static final int ENTRY_DATA_SIZE   = 176; // 8 bytes
    public static final int ENTRY_ORIG_SIZE   = 184; // 8 bytes
    public static final int ENTRY_ALGORITHM   = 192; // 4 bytes
    public static final int ENTRY_COMPRESSED  = 196; // 1 byte
    // 3 bytes padding → total 200

    private PackFormat() {}
}
