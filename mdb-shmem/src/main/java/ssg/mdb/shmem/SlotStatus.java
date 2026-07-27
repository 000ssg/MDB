package ssg.mdb.shmem;

public enum SlotStatus {
    FREE(ShmemLayout.STATUS_FREE),
    PENDING(ShmemLayout.STATUS_PENDING),
    IN_PROGRESS(ShmemLayout.STATUS_IN_PROGRESS),
    DONE(ShmemLayout.STATUS_DONE),
    ERROR(ShmemLayout.STATUS_ERROR);

    public final int code;
    SlotStatus(int code) { this.code = code; }

    public static SlotStatus fromCode(int code) {
        for (var v : values()) if (v.code == code) return v;
        throw new IllegalArgumentException("Unknown status code: " + code);
    }
}
