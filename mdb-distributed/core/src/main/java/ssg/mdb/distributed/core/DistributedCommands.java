package ssg.mdb.distributed.core;

/**
 * Command IDs for the distributed protocol (commands 20–28).
 *
 * <p>These extend the base command set defined in {@code ShmemLayout} (0–16).
 * They are transmitted over a separate length-prefixed JSON-over-TCP framing
 * (see {@link DistributedProtocol}) and are NOT related to the shmem slot format.
 */
public final class DistributedCommands {

    /** Remote node pushes a delta snapshot to the master for merging. */
    public static final int CMD_PUSH_DELTA         = 20;
    /** Master responds to a delta push confirming the merged snapshot. */
    public static final int CMD_COMMIT_DISTRIBUTED = 21;
    /** Master broadcasts PREPARE phase to all remotes (2PC). */
    public static final int CMD_PREPARE_TX         = 22;
    /** Master broadcasts COMMIT after successful prepare (2PC). */
    public static final int CMD_COMMIT_PREPARED    = 23;
    /** Master broadcasts ABORT after a failed prepare (2PC). */
    public static final int CMD_ABORT_PREPARED     = 24;
    /** Master notifies remotes of a vacuum operation and fragment ID remapping. */
    public static final int CMD_VACUUM_NOTIFY      = 25;
    /** Remote sends this to the master to announce it is ready to participate. */
    public static final int CMD_NODE_READY         = 26;
    /** Master sends the current snapshot name during the handshake. */
    public static final int CMD_SYNC_SNAPSHOT      = 27;
    /** Heartbeat ping from remote to master (or master to remote). */
    public static final int CMD_HEARTBEAT          = 28;
    /** Master notifies other remotes that a peer commit succeeded (unsolicited). */
    public static final int CMD_SYNC_NOTIFY        = 29;

    private DistributedCommands() {}
}
