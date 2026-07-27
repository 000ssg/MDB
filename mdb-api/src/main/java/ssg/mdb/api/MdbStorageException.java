package ssg.mdb.api;

/** Thrown when a fragment store operation fails. */
public class MdbStorageException extends MdbException {
    public MdbStorageException(String message) { super(message); }
    public MdbStorageException(String message, Throwable cause) { super(message, cause); }
}
