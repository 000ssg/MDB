package ssg.mdb.jni;

/**
 * JNI entry point. Maps to C functions in jni_bridge.cpp.
 *
 * <p>compressionMode: 0=SERVER_SIDE, 1=CLIENT_SIDE
 * algorithm: 0=LZ4, 1=SNAPPY, 2=ZSTD
 */
public final class MdbNative {

    static {
        NativeLibraryLoader.load();
    }

    private MdbNative() {}

    public static native int save(
            String basePath,
            String snapshot, String namespace, String table, String column, long fragmentId,
            byte[] data, int dataLen,
            int compressionMode, int algorithm
    );

    public static native byte[] load(
            String basePath,
            String snapshot, String namespace, String table, String column, long fragmentId,
            int compressionMode, int algorithm
    );

    public static native int delete(
            String basePath,
            String snapshot, String namespace, String table, String column, long fragmentId
    );

    public static native int exists(
            String basePath,
            String snapshot, String namespace, String table, String column, long fragmentId
    );

    /** Commit a transaction server-side (C++ TxManager). Returns 0=ok, -1=conflict, -2=ioerror. */
    public static native int commitTx(String basePath, String txSnapshot, String targetSnapshot);

    /** Rollback a transaction server-side (C++ TxManager). */
    public static native void rollbackTx(String basePath, String txSnapshot);
}
