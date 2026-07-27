# MDB — Code Overview

## Project Goals

MDB is a column-store database engine designed for high-throughput analytical workloads. Its core
design premise is a **split-role architecture**: Java owns all logical database structure
(namespaces, tables, columns, fragments, snapshots, transactions) while C++ or a pure Java server
handles fragment file I/O. Java and the storage layer communicate through one of two integration
modes — JNI (in-process) or shared-memory IPC (two separate processes).

Secondary goals:
- Pluggable compression (LZ4, Snappy, ZSTD) on either the Java side or the storage side.
- Structured fragments: per-fragment min/max/count metadata for server-side range pruning.
- Optimistic-concurrency transactions with conflict detection and nested transaction support.
- Write-behind cache with pack-file batching and read LRU cache, identical in Java and C++.
- Distributed deployment (master + remote nodes) with delta-push commit protocol.
- SQL bridge layer mapping row-oriented operations onto the columnar fragment model.
- Statistics instrumentation decoupled from core operations.

---

## Module Structure

```
MDB/
├── mdb-api/          — Public interfaces and value types (no logic, no dependencies)
├── mdb-core/         — Logical database structure manager (schema, fragments, snapshots)
├── mdb-shmem/        — Shared memory protocol layout (constants + slot codec)
├── mdb-compression/  — Java-side compression codecs (LZ4, Snappy, ZSTD)
├── mdb-jni/          — JNI bridge to the C++ native library
├── mdb-ipc/          — Shmem/TCP/UDP client stores + server lifecycle management
├── mdb-cache/        — Write-behind queue, read LRU cache, pack-file support
├── mdb-tx/           — Optimistic-concurrency transaction manager
├── mdb-server-java/  — Pure Java drop-in for the C++ server; benchmarks
├── native/           — C++ server, JNI library, cache, transaction manager
├── sql/
│   ├── api/          — SQL bridge contracts: RowStore, SchemaView/Editor, SqlTypeRegistry
│   ├── core/         — SQL bridge implementations
│   └── server/       — Server-side SQL utilities (SchemaChangePublisher, RowIdEncoder)
├── mdb-stat/
│   ├── api/          — Stats interfaces (StatsRegistry, ServerStats, TxStats, NodeStats)
│   └── core/         — Default and NoOp implementations, InstrumentedFragmentStore
└── mdb-distributed/
    ├── api/          — Distributed cluster types (NodeDescriptor, DistributedConfig, …)
    ├── core/         — Delta-push protocol, MasterChannel, RemoteFragmentStore
    └── server/       — DistributedMdbServer orchestrator, RemoteNodeAcceptor
```

Full per-module documentation is linked in [README.md](README.md) and in each module's own README.

---

## Component Decomposition and Rationale

### mdb-api (zero-dependency contract layer)

All interfaces and value types live here. Depending on `mdb-api` is safe for any module and for
external consumers without pulling in any logic or native dependencies.

Key types: `FragmentStore`, `Fragment`, `FragmentId`, `MdbConfig`, `CompressionCodec`,
`StructuredFragmentMeta`, `ByteSlice`, `NoValue`, `TableDescriptor`, `ColumnDescriptor`,
`VacuumRequest`, `DropRequest`, `TemporaryNamespace`.

**Decision**: keep exceptions (`MdbException`, `MdbStorageException`, `ConflictException`, etc.)
in this module too — consumers need to catch them without depending on implementation modules.

### mdb-core (logical schema manager)

`DatabaseImpl` composes three registries (`NamespaceRegistry`, `SnapshotRegistry`,
`FragmentRegistry`) and one `ColumnDataManager`. It is deliberately free of compression and
transaction logic — those are injected as `FragmentStore` decorators.

**Decision**: snapshot creation copies only registry metadata, not data files. This makes
snapshots near-instant regardless of fragment count. Callers that need data-file copies must do
them explicitly.

### mdb-shmem (wire protocol)

`ShmemLayout` contains only integer constants; `CommandSlot` wraps a `ByteBuffer` slice.
The layout must stay byte-for-byte identical to `native/include/shmem_layout.h`.

**Decision**: duplicate constants in Java and C++ rather than generating them from a shared
source, to keep the build simple. `ShmemLayoutTest` acts as the canonical guard.

### mdb-compression (codec factory)

Thin wrappers over lz4-java, snappy-java, and zstd-jni. Wire format: 4-byte LE original-size
prefix + compressed payload — identical to the C++ `Compressor` class.

**Decision**: compression is excluded from `mdb-api` and `mdb-core`. All compression runs at
the integration boundary (JNI, IPC, or Java server).

### mdb-jni / mdb-ipc (integration adapters)

Both implement `FragmentStore`. `JniFragmentStore` delegates to C++ via `MdbNative` static native
methods. `ShmemFragmentStore` writes command slots into a file-backed mmap region and polls for
completion. `TcpFragmentStore` and `UdpFragmentStore` implement the same binary wire protocol over
sockets.

**Decision**: three transports in `mdb-ipc` (shmem, TCP, UDP) share the same `SocketProtocol`
binary framing. The Java server (`mdb-server-java`) implements the server side of all three.

### mdb-cache (write-behind + read LRU)

`CachingFragmentStore` wraps any `FragmentStore`. Write-behind: fragments are queued and flushed
in batches (optionally packed into `.pack` files). Read LRU: loaded fragments are cached with
TTL and max-bytes eviction.

`CacheConfigConflictException` prevents stacking two write-behind caches (which would break flush
semantics). Stacking two read caches is allowed.

The C++ equivalent (`native/src/fragment_cache.cpp`) implements the same semantics; both read
each other's `.pack` files.

### mdb-tx (transaction manager)

`TransactionManagerImpl` implements optimistic concurrency:
1. Writes go to an isolated `_tx_<id>_v<ver>` snapshot.
2. On commit: version check, structured-fragment validation, content-based conflict hook, merge
   to target snapshot, cleanup.
3. `_temp` namespace fragments are never merged to live (used for ephemeral join buffers etc.).
4. Nested transactions: inner commits into outer's snapshot; conflict check is against outer's
   written set.

`TransactionalFragmentStore` is the per-call decorator that routes reads/writes through the
active transaction. It is not thread-safe by design; callers create one instance per thread.

### mdb-server-java (pure Java server)

`JavaMdbServer` builder wires together a `FileFragmentStore` or `InMemoryFragmentStore`, optional
`CachingFragmentStore`, `PrimaryKeyIndex`, and `TableLockManager`. It then starts:
- `JavaShmemServer` — handles shmem command slots via `MappedByteBuffer` + per-slot `Object` locks.
- `JavaTcpServer` — thread-per-connection, persistent keep-alive.
- `JavaUdpServer` — datagram server.

`JavaMdbServerThread` wraps the server for in-process use in functional tests.

`DirectMdbServer` skips the wire layer entirely: operations go directly to the fragment store,
transaction manager, and type validator without any serialization.

### sql/ (SQL bridge)

`ColumnStoreRowStore` maps `(rowId) → (fragmentId, rowIndex)` using `RowIdEncoder`. Rows are
read by loading one fragment per column and decoding the encoded value at the target row index.

`MdbSchemaEditor`/`MdbSchemaView` keep schema in a `TableDescriptorStore` (either `JsonTableDescriptorStore`
for file-backed persistence or the in-memory variant used in tests).

`BufferingStreamIngester` auto-flushes when `rowsPerFragment` rows accumulate and prepends a
`_ts` timestamp column.

**Decision**: `ColumnType.DECIMAL` is encoded as a fixed-point scaled long (stored as INT column
with a separate scale field) rather than floating-point, to avoid rounding during range queries.

### mdb-stat (optional instrumentation)

`InstrumentedFragmentStore` is a zero-allocation (AtomicLong increment) decorator. If
`StatsLevel.MINIMAL` is configured, `StatsRegistryFactory.create()` returns `NoOpStatsRegistry`
(all methods are no-ops with `@Inlinable`-style constant propagation).

### mdb-distributed (optional clustering)

`DistributedMdbServer` runs either as master (starts `RemoteNodeAcceptor` on coordPort =
dataPort+1) or as remote (opens a `MasterChannel` TCP connection to master).

`RemoteFragmentStore.commitDelta()` copies the tx snapshot to a staging dir, filters out
`_temp` fragments, then sends CMD_PUSH_DELTA over the master channel. The master merges with
a two-layer defence (remote filters before sending; master filters on receive).

`StaticClusterConfig` enforces: exactly one MASTER node, unique node IDs, local node present
in the node list.

---

## Key Design Decisions

| Decision | Rationale |
|----------|-----------|
| Fragment addressing includes snapshot | Enables snapshot isolation without copying data files; snapshot = pointer to existing files |
| `_live` as live-data snapshot component | Avoids empty-string in paths, consistent with C++ side |
| Polling synchronization for shmem slots | Simpler than semaphores; low latency (µs spin) acceptable for single-operation IPC |
| File-backed mmap instead of `shm_open` | `shm_open` objects are not filesystem-visible on macOS; file-backed mmap works on both macOS and Linux identically |
| Per-slot `Object` locks in Java shmem server | Avoids `Unsafe.compareAndSwapInt(null, addr)` which segfaults on OpenJDK 25 |
| 4-byte LE size prefix in compression wire format | Allows either side (Java or C++) to decompress regardless of who compressed |
| `_temp` namespace skipped on commit and delta-push | Lets transaction code accumulate join spill data without polluting live storage |
| Two-layer temp-namespace defence | Remote filters before push; master filters on receive — defense in depth |
| OptimisticConcurrency with version counters | Lock-free reads; conflicts are rare in the column-partitioned write pattern |
| Separate `ConflictDetector` interface | Extension point for domain-specific merge logic (e.g. last-writer-wins for certain columns) |
| `CacheConfigConflictException` on double write cache | Prevents silent double-flush bugs when decorating an already-cached store |
| DECIMAL stored as scaled long | Deterministic ordering for range queries; no floating-point drift |

---

## Inconsistencies, Inefficiencies, and Ambiguities

### 1. `StructuredFragmentMeta.FLAG_MODIFIED` deprecated alias vs row-flag nibble layout

The nibble layout defines bit 3 as the MODIFIED bit (`MODIFIED_BIT_NIBBLE = 0x08`). The old
`FLAG_MODIFIED = 3` (now deprecated as `FLAG_HAS_VALUE | MODIFIED_BIT_NIBBLE = 0x0B`) alias
existed when 3 was the "modified" sentinel value. The test `commitValidation_modifiedFlagThrows`
was written with the old value `0x03` which no longer sets the modified bit — **this was the
failing test fixed in this session** (changed to use `MODIFIED_BIT_NIBBLE`).

**Proposal**: remove the deprecated `FLAG_MODIFIED`, `FLAG_NULL_VALUE`, and `FLAG_NOT_CHANGED`
aliases entirely in the next breaking version to prevent future confusion.

### 2. `FragmentId.toPath()` uses `_live` for empty snapshot, but `TransactionImpl.txSnapshot()` may produce snapshot names containing `_v0`

The path scheme `_tx_<id>_v<ver>` contains underscores that are also used by the `_live` and
`_temp` conventions. There is no formal enumeration of reserved snapshot name prefixes, making
it possible for a user-supplied snapshot name to collide.

**Proposal**: document reserved prefixes (`_live`, `_tx_`, `_temp`) in `MdbConfig` or
`TemporaryNamespace`, and add a `SnapshotName.validate(String)` utility that rejects reserved
prefixes in user-supplied names.

### 3. `ColumnDataManager` integer fragment index vs `FragmentId` long fragmentId

`ColumnDataManager.writeColumn` uses `int f` for the loop counter but creates `FragmentId` with
`long` fragmentId. For columns exceeding ~2 billion fragments (> 2B × 65535 rows ≈ 140 trillion
rows), the `int` loop would silently overflow.

**Proposal**: change the loop variable to `long` in `ColumnDataManager`. This is a latent bug
that only manifests at extremely large scale but is trivial to fix.

### 4. `TransactionalFragmentStore` is not thread-safe but no warning in Javadoc

The class uses a `volatile currentTx` field but does no atomic set-and-use; a race between
`withTransaction(tx)` and concurrent `save()`/`load()` is possible if the same store instance is
shared across threads.

**Proposal**: add a clear thread-safety warning to the class Javadoc and consider adding an
assertion `assert Thread.holdsLock(this)` in debug builds or using a `ThreadLocal<Transaction>`
variant as an alternative API.

### 5. `CachingFragmentStore` pack-file path uses a flat temp directory

Pack files are written to the provided `tmp` directory with a timestamp-based name, not into the
shard's namespace/table subdirectory. This makes it harder to scope pack-file cleanup to a single
namespace or table during vacuum.

**Proposal**: mirror the fragment path structure in pack-file naming
(`<tmp>/<snapshot>/<ns>/<table>/<col>/<timestamp>.pack`) to allow targeted cleanup.

### 6. `mdb-distributed` uses hard-coded port offsets (`coordPort = dataPort + 1`)

The coordination port is always `dataPort + 1`. This cannot be overridden, which makes it
impossible to run master and remote on the same host with custom port mappings.

**Proposal**: add an explicit `coordPort` field to `NodeDescriptor` or `DistributedServerConfig`,
defaulting to `dataPort + 1` for backward compatibility.

### 7. `BUILD_COST_REPORT.md` has TBD entries for sessions 13–16

Sessions 13–16 have `~TBD` token counts. This leaves the cost report with incomplete data.

**Proposal**: fill in actual token counts from session completion logs, or mark them as
"not available" with an explanatory note.

---

## Test Coverage Summary

| Module | Unit tests | Functional/integration | Benchmark | Total |
|--------|-----------|----------------------|-----------|-------|
| `mdb-api` | 42 (14 original + 12 ByteSlice + 16 value types) | — | — | 42 |
| `mdb-core` | 27 (18 original + 9 NamespaceRegistry) | — | — | 27 |
| `mdb-shmem` | 3 | — | — | 3 |
| `mdb-compression` | 6 | — | — | 6 |
| `mdb-jni` | — | 6 (integration, opt-in) | 6 (opt-in) | 12 |
| `mdb-ipc` | — | 15 (integration, opt-in) | 4 (opt-in) | 19 |
| `mdb-tx` | 34 (27 original + 7 factory/close) | — | — | 34 |
| `mdb-cache` | 32 | — | — | 32 |
| `mdb-server-java` | — | 78 | 26 (opt-in) | 104 |
| `sql/core` | 30 | — | — | 30 |
| `sql/server` | 6 | — | — | 6 |
| `mdb-stat` | 33 (22 original + 11 InstrumentedStore/Factory) | — | — | 33 |
| `mdb-distributed` | 12 (new: NodeEventBus + StaticClusterConfig) | 28 | — | 40 |
| **Total non-integration** | **~225** | — | — | **~225** |

> Integration tests require `-Dmdb.integration=true`. Benchmark tests require `-Dmdb.benchmark=true`.
> Normal `mvn test` runs all non-integration, non-benchmark tests.

---

## Cross-References

- Architecture details: [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md)
- Data flow diagrams: [doc/DATA_FLOW.md](doc/DATA_FLOW.md)
- Transaction design: [doc/TRANSACTIONS.md](doc/TRANSACTIONS.md)
- Caching design: [doc/CACHING.md](doc/CACHING.md)
- Distributed mode: [doc/DISTRIBUTED.md](doc/DISTRIBUTED.md)
- Temporary namespace: [doc/TEMPORARY_NAMESPACE.md](doc/TEMPORARY_NAMESPACE.md)
- Build cost report: [doc/BUILD_COST_REPORT.md](doc/BUILD_COST_REPORT.md)
- Requirements history: [doc/REQUIREMENTS.md](doc/REQUIREMENTS.md)
- Per-module overviews:
  - [mdb-api/CODE_OVERVIEW.md](mdb-api/CODE_OVERVIEW.md)
  - [mdb-core/CODE_OVERVIEW.md](mdb-core/CODE_OVERVIEW.md)
  - [mdb-tx/CODE_OVERVIEW.md](mdb-tx/CODE_OVERVIEW.md)
  - [mdb-cache/CODE_OVERVIEW.md](mdb-cache/CODE_OVERVIEW.md)
  - [mdb-server-java/CODE_OVERVIEW.md](mdb-server-java/CODE_OVERVIEW.md)
  - [mdb-stat/CODE_OVERVIEW.md](mdb-stat/CODE_OVERVIEW.md)
  - [mdb-distributed/CODE_OVERVIEW.md](mdb-distributed/CODE_OVERVIEW.md)
  - [sql/CODE_OVERVIEW.md](sql/CODE_OVERVIEW.md)
