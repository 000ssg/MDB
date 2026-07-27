package ssg.mdb.api;

/**
 * Determines which tier is responsible for compressing/decompressing fragment data.
 */
public enum CompressionMode {
    /**
     * Server tier handles compression. Client writes uncompressed data;
     * the server compresses on save and decompresses on load.
     */
    SERVER_SIDE,

    /**
     * Client tier handles compression. Client compresses before writing;
     * the server treats the bytes as opaque. Client decompresses after load.
     */
    CLIENT_SIDE
}
