package ssg.mdb.api;

/** Thrown when compression or decompression fails. */
public class MdbCompressionException extends MdbException {
    public MdbCompressionException(String message) { super(message); }
    public MdbCompressionException(String message, Throwable cause) { super(message, cause); }
}
