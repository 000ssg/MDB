# mdb-ipc — Two-Process Shared Memory IPC Client

[![Java](https://img.shields.io/badge/Java-21+-orange.svg)]()

Connects Java fragment operations to a separate `mdb-server` C++ process via a shared memory
command slot protocol.

## Key Classes

| Class | Description |
|-------|-------------|
| `ShmemFragmentStore` | `FragmentStore` that dispatches to C++ via shared memory IPC |
| `ShmemChannel` | Opens and maps the POSIX shared memory segment |
| `ShmemServerProcess` | Starts/stops the `mdb-server` C++ process for tests |

## Requirements

1. Build `native/` with CMake (produces `mdb-server`).
2. Start the server: `./mdb-server --shmem /mdb_shmem --base /var/mdb/data`
3. Or let `ShmemServerProcess` start it automatically (set `-Dmdb.server.path=...`).

## Integration Test

```bash
mvn test -pl mdb-ipc -Dmdb.integration=true \
    -Dmdb.server.path=/path/to/native/build/mdb-server
```

## Shared Memory Location

| OS | Path |
|----|------|
| Linux | `/dev/shm/<name>` |
| macOS | `/private/tmp/<name>` |
