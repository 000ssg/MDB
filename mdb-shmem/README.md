# mdb-shmem — Shared Memory Protocol Codec

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 3](https://img.shields.io/badge/tests-3-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Defines the binary layout of the shared memory segment and provides a `ByteBuffer`-based
encoder/decoder for command slots. No OS-level shared memory operations — those are handled
by `mdb-jni` and `mdb-ipc`.

## Key Classes

| Class | Description |
|-------|-------------|
| `ShmemLayout` | Constants for all byte offsets (must match `native/include/shmem_layout.h`) |
| `CommandSlot` | ByteBuffer wrapper for one command slot: typed getters and setters |
| `CommandType` | Enum: LOAD, SAVE, DELETE, EXISTS, SHUTDOWN |
| `SlotStatus` | Enum: FREE, PENDING, IN_PROGRESS, DONE, ERROR |

## Protocol Summary

1. Java writes command fields into a FREE slot and sets status = PENDING.
2. C++ server detects PENDING, sets IN_PROGRESS, executes the command.
3. C++ writes result data into the arena and sets status = DONE or ERROR.
4. Java reads result and marks slot as FREE.

See [root DATA_FLOW.md](../doc/DATA_FLOW.md) for full sequence diagrams.
