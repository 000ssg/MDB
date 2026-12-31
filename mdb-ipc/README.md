# mdb-ipc — Two-Process Shared Memory IPC Client

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 0](https://img.shields.io/badge/tests-0-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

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

Tag/property-gated — excluded from the normal run in both build systems.
Requires a native build (`native/build/mdb-server`):

```bash
mvn test -pl mdb-ipc -Dmdb.integration=true \
    -Dmdb.server.path=/path/to/native/build/mdb-server
./gradlew :mdb-ipc:test -Pmdb.integration=true \
    -Pmdb.server.path=/path/to/native/build/mdb-server
```

## Shared Memory Location

| OS | Path |
|----|------|
| Linux | `/dev/shm/<name>` |
| macOS | `/private/tmp/<name>` |
