package ssg.mdb.distributed.api;

/** Lifecycle status of a distributed node. */
public enum NodeStatus {
    /** Node is initialising; not yet accepting client connections. */
    STARTING,
    /** Node is connected and operating normally. */
    READY,
    /** Node is connected but operating in a degraded state (e.g. master temporarily unreachable). */
    DEGRADED,
    /** Node is not reachable. */
    OFFLINE
}
