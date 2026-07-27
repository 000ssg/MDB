# mdb-ipc Architecture

## Purpose
Two-process fragment store client. Java communicates with a separate C++ `mdb-server` daemon
via a shared memory command slot ring buffer.

## Protocol State Machine

```mermaid
stateDiagram-v2
    [*] --> FREE
    FREE --> PENDING : Java writes command
    PENDING --> IN_PROGRESS : C++ picks up
    IN_PROGRESS --> DONE : C++ success
    IN_PROGRESS --> ERROR : C++ error
    DONE --> FREE : Java reads result
    ERROR --> FREE : Java reads error
```

## Slot Allocation
`ShmemFragmentStore` maintains a boolean `slotInUse[]` array protected by a `synchronized` block.
`acquireSlot()` scans for a FREE entry with exponential backoff. If all slots are occupied for
30 seconds, it throws `MdbException`.

## Shared Memory: File-Backed mmap (not POSIX shm_open)

The original design used `shm_open(2)`. This was abandoned because on **macOS**, `shm_open`
creates kernel-managed `PSXSHM` objects that are **not visible in the filesystem**. They cannot
be opened via `java.io.RandomAccessFile` or `FileChannel.open()`. The workaround of resolving
`/private/tmp/<name>` does not work — those paths do not exist.

**Current approach**: the C++ server creates a regular file at the path given by `--shmem`,
truncates it to the required size, and maps it with `mmap(MAP_SHARED)`. Java opens the same
file with `RandomAccessFile` and maps it via `FileChannel.map(READ_WRITE, 0, size)`.

This is semantically identical to POSIX shared memory for IPC: both sides share the same
physical memory pages via `MAP_SHARED`. It works on both macOS and Linux.

```
/tmp/mdb_shmem               ← backing file created by C++ server
       │
       ├─ mmap(MAP_SHARED) ← C++ mdb-server (reads/writes slots)
       └─ FileChannel.map   ← Java ShmemChannel (writes/reads slots)
```

`MdbConfig.shmemName()` must be a full absolute file path. Integration tests use a
pid-suffixed path (`/tmp/mdb_test_shmem_<pid>`) so parallel test runs don't collide.

The C++ server calls `::unlink(path)` on shutdown to clean up the file.
