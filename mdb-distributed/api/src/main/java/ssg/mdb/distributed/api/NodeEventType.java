package ssg.mdb.distributed.api;

/** Types of events published on the {@code NodeEventBus}. */
public enum NodeEventType {
    JOINED,
    LEFT,
    COMMIT,
    CONFLICT,
    VACUUM,
    HEARTBEAT
}
