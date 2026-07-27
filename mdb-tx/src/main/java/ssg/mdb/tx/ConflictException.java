package ssg.mdb.tx;

import ssg.mdb.api.MdbException;

/** Thrown when a transaction cannot be committed due to a conflict. */
public class ConflictException extends MdbException {
    private final String conflictingFragment;
    public ConflictException(String fragmentPath, String detail) {
        super("Conflict on fragment '" + fragmentPath + "': " + detail);
        this.conflictingFragment = fragmentPath;
    }
    public String conflictingFragment() { return conflictingFragment; }
}
