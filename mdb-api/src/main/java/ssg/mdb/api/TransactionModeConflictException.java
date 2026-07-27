package ssg.mdb.api;

/** Thrown when client and server both try to handle transactions. */
public class TransactionModeConflictException extends MdbException {
    public TransactionModeConflictException(String message) { super(message); }
}
