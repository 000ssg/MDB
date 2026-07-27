package ssg.mdb.distributed.api;

/** The role a node plays in a distributed MDB cluster. */
public enum NodeRole {
    /** Coordinates writes from all remote nodes; the single source of truth. */
    MASTER,
    /** Executes transactions locally and pushes committed deltas to the master. */
    REMOTE
}
