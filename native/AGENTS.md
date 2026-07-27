# MDB Native — C++ Development Guide

## Class Overview

| Class / Struct | Header | Role |
|----------------|--------|------|
| `FragmentPath` | `mdb_types.h` | Value type: snapshot, ns, table, column, fragmentId |
| `CompressionMode` | `mdb_types.h` | Enum: SERVER\_SIDE or CLIENT\_SIDE |
| `CommandType` | `mdb_types.h` | Enum: LOAD SAVE DELETE EXISTS SHUTDOWN COMMIT\_TX ROLLBACK\_TX SEARCH\_FRAGMENTS CAPABILITIES VALIDATE\_TX |
| `FragmentStore` | `fragment_store.h` | Abstract base: save / load / remove / exists |
| `FileFragmentStore` | `fragment_store.h` | Concrete file-backed implementation |
| `CacheConfig` | `fragment_cache.h` | Configuration struct for the caching layer |
| `CachingFragmentStore` | `fragment_cache.h` | Write-behind queue + read LRU + pack files |
| `Compressor` | `compressor.h` | Static compress / decompress using LZ4 or ZSTD |
| `TxManager` | `tx_manager.h` | commitTx / rollbackTx with optimistic version locking |
| `ShmemServer` | `shmem_server.h` | Shared memory command loop with worker thread pool |
| `SocketServer` | `socket_server.h` | TCP accept loop and UDP recv loop |
| `ColumnDescriptor` / `TableDescriptor` | `column_descriptor.h` | Schema types; JSON load/save via nlohmann/json; `TableDescriptor::tryLoad()` resolves schema file with `_live` fallback |
| `TypeValidator` | `type_validator.h` / `type_validator.cpp` | Validates typed fragment data against `ColumnDescriptor`; `validateFragment()` for fixed+variable layout |
| `ByteSlice` | `byte_slice.h` | Read-only sliding window over a `const uint8_t*` buffer; zero-copy sequential reads |
| `MutableByteSlice` | `byte_slice.h` | Mutable sliding window over a `uint8_t*` buffer; zero-copy sequential writes |
| `DistributedServer` | `distributed_server.h` | TCP coordination server on `--coord-port`; handles commands 20-29; full 2PC (PREPARE_TX/COMMIT_PREPARED/ABORT_PREPARED), delta push, `CMD_SYNC_NOTIFY` broadcast via `clientFds_` |
| `PartialFragmentHeader` | `fragment_flags.h` | Header struct for `.pfrag` partial fragment files; contains `PFRAG_MAGIC`, `full_row_count`, `partial_count`, `row_index[]` |
| `fragment_flags.h` | `fragment_flags.h` | All flag constants (`FLAG_NO_VALUE/NULL/DEFAULT/HAS_VALUE`, `MODIFIED_BIT`), `PFRAG_MAGIC`, `CAP_PARTIAL_FRAGMENT` capability bit, and inline helpers (`valueState`, `isModified`, `makeFlag`, `isAbsent`) |

## Adding a New Command Type

1. Add the new enum value to `CommandType` in `mdb_types.h`.
2. Handle the new case in `ShmemServer::processSlot()` (`shmem_server.cpp`).
3. Handle the new case in `SocketServer::processRequest()` (`socket_server.cpp`).
4. Add the corresponding slot field offsets to `shmem_layout.h` if new fields are needed.
5. Mirror the layout change in `ShmemLayout.java` (critical — must stay in sync).

## Cache Integration with the TX Manager

The caching layer is transparent to the TX manager. Before calling `TxManager::commitTx()`,
the server calls `CachingFragmentStore::flushSnapshot(txSnapshot)`. This extracts all
queued writes for that snapshot from the write queue and flushes them to disk (as individual
`.frag` files or a `.pack` file) before the commit merges the snapshot into the target.

```
COMMIT_TX received
  → cachingStore_->flushSnapshot(txSnap)   // ensure tx writes are on disk
  → txManager_.commitTx(basePath, txSnap, targetSnap)  // merge snapshot
```

This guarantees that the TX manager sees all fragment files when it copies them.

## Pack File Format

Pack files (`.pack`) group multiple fragments into one file for efficient writes.
The format is identical between Java and C++ and is defined in `fragment_cache.h`.

| Region | Size | Content |
|--------|------|---------|
| Header | 16 bytes | magic(8) + version(4) + count(4) |
| Index | count × 196 bytes | per-fragment: path fields, data offset, data size |
| Data | variable | concatenated fragment bytes |

Each index entry is 196 bytes:

| Offset | Size | Field |
|--------|------|-------|
| 0 | 64 | snapshot (null-padded UTF-8) |
| 64 | 32 | namespace |
| 96 | 32 | table |
| 128 | 32 | column |
| 160 | 4 | fragmentId (LE int32) |
| 164 | 8 | dataOffset (LE int64, from data section start) |
| 172 | 8 | dataSize (LE int64) |
| 180 | 8 | origSize (LE int64) |
| 188 | 4 | algorithm (LE int32) |
| 192 | 1 | compressed flag (0/1) |
| 193 | 3 | padding |

## Third-Party Dependencies

| Library | Version | Location | How used |
|---------|---------|----------|----------|
| nlohmann/json | 3.11.3 | `include/nlohmann/json.hpp` | JSON serialisation for `_schema.json` files (header-only, bundled) |
| GoogleTest | 1.14.0 | FetchContent at build time | Unit tests |

## Critical Layout Constraint

`shmem_layout.h` and `ShmemLayout.java` must remain byte-for-byte identical.
Any change to slot offsets, field sizes, or the magic value requires simultaneous
updates to both files.

## Thread Safety

- `FileFragmentStore`: per-file `shared_mutex` from a global map; concurrent reads are allowed.
- `CachingFragmentStore`: `wqMutex_` protects the write queue; `rcMutex_` protects the read LRU.
  The two mutexes are never held simultaneously, so there is no deadlock risk.
- `ShmemServer`: uses atomic CAS on slot status (PENDING → IN\_PROGRESS) so multiple worker
  threads safely share the slot ring buffer without a global lock.
- `SocketServer`: each TCP connection runs on its own detached thread with its own local store
  reference; UDP datagrams are handled sequentially on one thread.

## Distributed Protocol

`DistributedServer` (`distributed_server.h` / `distributed_server.cpp`) is compiled into
`mdb-server` and activated when `--coord-port <N>` is passed on the command line.

### Wire Format

```
[4 bytes BE: command id][4 bytes BE: payload length][payload: UTF-8 JSON]
```

Delta payload (after `CMD_PUSH_DELTA` header frame):
```
[4 bytes: fragment count]
  per fragment:
    [4 bytes: meta JSON length][meta JSON bytes]
    [4 bytes: data length][data bytes — .sfrag or .pfrag bytes]
```

### Command Handling (20-29)

| ID | Constant              | Handler                                      |
|----|-----------------------|----------------------------------------------|
| 20 | `CMD_PUSH_DELTA`      | Receive delta; merge fragments; reply 21     |
| 21 | `CMD_COMMIT_DISTRIBUTED` | Reply only (master → remote)              |
| 22 | `CMD_PREPARE_TX`      | Broadcast PREPARE to all `clientFds_`        |
| 23 | `CMD_COMMIT_PREPARED` | Broadcast COMMIT to all `clientFds_`         |
| 24 | `CMD_ABORT_PREPARED`  | Broadcast ABORT to all `clientFds_`          |
| 25 | `CMD_VACUUM_NOTIFY`   | No-op stub (remapping not yet implemented)   |
| 26 | `CMD_NODE_READY`      | Register remote; reply with `CMD_SYNC_SNAPSHOT` |
| 27 | `CMD_SYNC_SNAPSHOT`   | Reply only (master → remote)                 |
| 28 | `CMD_HEARTBEAT`       | Echo back                                    |
| 29 | `CMD_SYNC_NOTIFY`     | Broadcast to all `clientFds_` (peer commit)  |

`SocketServer` and `ShmemServer` both return **error 99** for any command in the 20-29 range.

### Partial Fragment Handling

When a delta payload contains `.pfrag` bytes (detected via `PFRAG_MAGIC`), `TxManager` calls
`mergePartialIntoFull()` before the commit snapshot is applied. The merge reads the row-index
array from `PartialFragmentHeader` and copies each partial entry to the correct offset in the
full fragment, then writes the result as a normal `.sfrag`.

### Capability Bits

| Bit | Constant                | Meaning |
|-----|-------------------------|---------|
| 0   | `CAP_STRUCTURED`        | Server supports `.sfrag` structured fragments |
| 1   | `CAP_PARTIAL_FRAGMENT`  | Server supports `.pfrag` partial fragments    |

## macOS Notes

Shared memory uses a plain file in `/tmp` via `::open` + `mmap(MAP_SHARED)`, not `shm_open`.
This is required because `shm_open` on macOS creates PSXSHM kernel objects that are not
filesystem-visible and cannot be mapped by Java's `FileChannel.map()`.
