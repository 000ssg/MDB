# mdb-server-java — Code Overview

See also: [Top-level overview](../docs/CODE_OVERVIEW.md)

## Purpose

`mdb-server-java` is a pure Java drop-in replacement for the C++ `mdb-server` binary. It exposes
the same wire protocol (shmem command slots, TCP, UDP) so any existing `ShmemFragmentStore`,
`TcpFragmentStore`, or `UdpFragmentStore` client can connect to it without change.

Additional responsibilities:
- `InMemoryFragmentStore` and `FileFragmentStore` for in-process and file-backed storage.
- `PrimaryKeyIndex` for indexed column rank-prefix encoding.
- `TableLockManager` for table-scoped write serialization.
- `DeltaSnapshotDescriptor` for delta-chain materialization.
- Benchmark tests (`CrmBenchmarkTest`) and integrity tests (`CrmIntegrityTest`).

## Components

| Class | Role |
|-------|------|
| `JavaMdbServer` | Builder-pattern orchestrator; wires all components and starts worker threads |
| `JavaMdbServerThread` | In-process wrapper for `JavaMdbServer`; used in functional tests (`start()`/`close()`) |
| `DirectMdbServer` | Bypass-wire mode: operations go directly to store/tx-manager/validator; no serialization |
| `JavaShmemServer` | Shmem worker: `MappedByteBuffer` + per-slot `Object` locks; replaces `Unsafe`-based CAS |
| `JavaTcpServer` | TCP worker: thread-per-connection, persistent keep-alive |
| `JavaUdpServer` | UDP worker: datagram server |
| `FileFragmentStore` | Atomic file I/O: write-to-tmp-then-rename; `.sfrag` vs `.frag` detection |
| `InMemoryFragmentStore` | `ConcurrentHashMap`-backed store; no disk I/O; used in benchmarks and zero-latency tests |
| `JavaTxHandler` / `ShmemServerTransactionManager` / `TcpServerTransactionManager` | Server-side TX routing for each transport |
| `PrimaryKeyIndex` | Rank-prefix encoding for indexed/unique columns; binary search |
| `TableLockManager` | `ReentrantReadWriteLock` per table for concurrent write serialization |
| `CompressionHelper` | Encode/decode fragment data between compressed and uncompressed forms |
| `DeltaSnapshotDescriptor` | Represents a delta snapshot node in the chain; used by materialize |

## Wire Protocol Handling

All three servers (`JavaShmemServer`, `JavaTcpServer`, `JavaUdpServer`) handle the same command
set: SAVE, LOAD, DELETE, EXISTS, COMMIT_TX, ROLLBACK_TX, SHUTDOWN, SEARCH_FRAGMENTS, CAPABILITIES,
VALIDATE_TX, SEARCH_ROWS, SEARCH_POLL, COMMIT_DELTA_TX, MATERIALIZE_SNAPSHOT, VACUUM, DROP.

For shmem, commands are dispatched through per-slot locks. For TCP/UDP, each command is a
synchronous request/response on a persistent connection.

## Key Design Note: MappedByteBuffer vs Unsafe

The original implementation used `Unsafe.compareAndSwapInt(null, address)` for lock-free slot
claiming. This causes a SIGSEGV on OpenJDK 25 when the raw memory address is passed as null
+offset. The current implementation uses per-slot `Object` locks, which is portable across all
JVM versions and trades theoretical lock-free throughput for reliability.

## Tests

Functional tests are in `src/test/java/ssg/mdb/server/`:
- `JavaServerFunctionalTest` — 11 tests: save/load, multi-fragment, not-found, delete, exists, caching, pack files, commit/rollback TX, shared store shmem+TCP, TCP transport
- `StructuredFragmentTest` — 6 tests: round-trip, range search CONTAINING/BELOW/IN_RANGE, delete, commit validation
- `TypeValidationTest` — 18 tests: schema round-trip, reference encoding, encoder for all types, nullable/length/range validation, partial fragment composer
- `VacuumTest` — 10 tests: table/namespace/db vacuum, cascade reference update
- `IndexedColumnTest` — 7 tests: rank encoding, binary search, primary key lookup
- `DeltaSnapshotTest` — 7 tests: delta commit, chain walk, materialization
- `CascadeDeleteTest` — 5 tests: referential integrity on drop
- `ReferentialIntegrityTest` — 4 tests: REFERENCE column validation
- `SearchRowsTest` — 5 tests: row-level search
- `ConcurrentStructuredFragmentTest` — 2 tests: concurrent writer isolation
- `CrmIntegrityTest` — 3 tests: full CRM schema integrity
