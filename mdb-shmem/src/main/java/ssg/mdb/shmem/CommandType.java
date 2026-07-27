package ssg.mdb.shmem;

public enum CommandType {
    LOAD(ShmemLayout.CMD_LOAD),
    SAVE(ShmemLayout.CMD_SAVE),
    DELETE(ShmemLayout.CMD_DELETE),
    EXISTS(ShmemLayout.CMD_EXISTS),
    SHUTDOWN(ShmemLayout.CMD_SHUTDOWN),
    COMMIT_TX(ShmemLayout.CMD_COMMIT_TX),
    ROLLBACK_TX(ShmemLayout.CMD_ROLLBACK_TX),
    SEARCH_FRAGMENTS(ShmemLayout.CMD_SEARCH_FRAGMENTS),
    CAPABILITIES(ShmemLayout.CMD_CAPABILITIES),
    VALIDATE_TX(ShmemLayout.CMD_VALIDATE_TX),
    SEARCH_POLL(ShmemLayout.CMD_SEARCH_POLL),
    SEARCH_ROWS(ShmemLayout.CMD_SEARCH_ROWS),
    COMMIT_DELTA_TX(ShmemLayout.CMD_COMMIT_DELTA_TX),
    MATERIALIZE_SNAPSHOT(ShmemLayout.CMD_MATERIALIZE_SNAPSHOT),
    VACUUM(ShmemLayout.CMD_VACUUM),
    DROP_TABLE_DATA(ShmemLayout.CMD_DROP_TABLE_DATA),
    DROP_TABLE(ShmemLayout.CMD_DROP_TABLE),
    // Distributed extension commands
    PUSH_DELTA(ShmemLayout.CMD_PUSH_DELTA),
    COMMIT_DISTRIBUTED(ShmemLayout.CMD_COMMIT_DISTRIBUTED),
    PREPARE_TX(ShmemLayout.CMD_PREPARE_TX),
    COMMIT_PREPARED(ShmemLayout.CMD_COMMIT_PREPARED),
    ABORT_PREPARED(ShmemLayout.CMD_ABORT_PREPARED),
    VACUUM_NOTIFY(ShmemLayout.CMD_VACUUM_NOTIFY),
    NODE_READY(ShmemLayout.CMD_NODE_READY),
    SYNC_SNAPSHOT(ShmemLayout.CMD_SYNC_SNAPSHOT),
    HEARTBEAT(ShmemLayout.CMD_HEARTBEAT),
    SYNC_NOTIFY(ShmemLayout.CMD_SYNC_NOTIFY);

    public final int code;
    CommandType(int code) { this.code = code; }

    public static CommandType fromCode(int code) {
        for (var v : values()) if (v.code == code) return v;
        throw new IllegalArgumentException("Unknown command code: " + code);
    }
}
