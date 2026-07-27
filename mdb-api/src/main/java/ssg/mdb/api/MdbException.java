package ssg.mdb.api;

/** Base exception for all MDB errors. */
public class MdbException extends Exception {
    public MdbException(String message) { super(message); }
    public MdbException(String message, Throwable cause) { super(message, cause); }
}
