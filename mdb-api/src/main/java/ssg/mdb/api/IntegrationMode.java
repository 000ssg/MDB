package ssg.mdb.api;

/**
 * Determines how Java and C++ communicate.
 */
public enum IntegrationMode {
    /** C++ runs inside the JVM process via JNI. */
    JNI,

    /** C++ runs as a separate process; communication via shared memory IPC. */
    SHARED_MEMORY_IPC
}
