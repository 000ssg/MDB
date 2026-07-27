package ssg.mdb.stat.api;

/** Types of fragment store operations that can be recorded by {@link ServerStats}. */
public enum OpType {
    LOAD,
    SAVE,
    DELETE,
    SEARCH,
    VACUUM,
    DROP
}
