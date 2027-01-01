# MDB Architecture

## Overview

MDB is a column-store database engine designed for high-throughput analytical workloads. Its core
design premise is a **split-role architecture**: Java owns all logical database structure
(namespaces, tables, columns, fragments, snapshots, transactions) while C++ or a pure Java server
handles fragment file I/O. Data is stored as **fragments** — fixed-size chunks of column data —
and Java coordinates I/O through a `FragmentStore` interface. Java and the storage layer
communicate through one of two integration modes — JNI (in-process) or shared-memory IPC (two
separate processes).

Secondary goals:

- Pluggable compression (LZ4, Snappy, ZSTD) on either the Java side or the storage side.
- Structured fragments: per-fragment min/max/count metadata for server-side range pruning.
- Optimistic-concurrency transactions with conflict detection and nested transaction support.
- Write-behind cache with pack-file batching and read LRU cache, identical in Java and C++.
- Distributed deployment (master + remote nodes) with delta-push commit protocol.
- SQL bridge layer mapping row-oriented operations onto the columnar fragment model.
- Statistics instrumentation decoupled from core operations.

## Layered Architecture

```mermaid
graph TD
    APP["Application / Tests"]
    CORE["mdb-core\nDatabaseImpl · Schema Registries · DbScanner · ColumnDataManager"]
    API["mdb-api\nFragmentStore interface · FragmentId · Fragment · MdbConfig"]
    SHMEM["mdb-shmem\nShmemLayout · CommandSlot protocol codec"]
    COMP["mdb-compression\nLZ4 · Snappy · ZSTD"]
    CACHE["mdb-cache\nCachingFragmentStore · PackFileWriter · PackFileReader"]
    TX["mdb-tx\nTransactionManagerImpl · TransactionalFragmentStore"]

    JNI_JAVA["mdb-jni\nJniFragmentStore · MdbNative · NativeLibraryLoader"]
    IPC_JAVA["mdb-ipc\nShmemFragmentStore · ShmemChannel · ShmemServerProcess"]
    JAVA_SRV["mdb-server-java\nJavaShmemServer · JavaTcpServer · JavaUdpServer"]

    JNI_CPP["libmdb_jni\njni_bridge · FileFragmentStore · Compressor"]
    IPC_CPP["mdb-server\nShmemServer · SocketServer · CachingFragmentStore"]

    APP --> CORE
    CORE --> API
    CORE --> CACHE
    CORE --> TX
    CACHE --> API
    TX --> API
    JNI_JAVA --> API
    JNI_JAVA --> SHMEM
    JNI_JAVA --> COMP
    IPC_JAVA --> API
    IPC_JAVA --> SHMEM
    IPC_JAVA --> COMP
    JAVA_SRV --> CACHE
    JAVA_SRV --> API

    JNI_JAVA --"JNI calls"--> JNI_CPP
    IPC_JAVA --"shared memory command slots"--> IPC_CPP
    IPC_JAVA --"shared memory command slots"--> JAVA_SRV
```

## Cache Stack

Both Java and C++ servers optionally wrap the underlying file store with a caching layer. The semantics are identical.

```mermaid
graph TD
    subgraph Java_Server["Java server"]
        JFS["FileFragmentStore\nJava atomic writes"]
        JC["CachingFragmentStore\nJava write queue + read LRU"]
        JFS --> JC
    end

    subgraph Cpp_Server["C++ server"]
        CFS["FileFragmentStore\nC++ filesystem IO"]
        CC["CachingFragmentStore\nC++ write queue + read LRU"]
        CFS --> CC
    end

    JC --"pack or individual .frag files"--> Disk[(Disk)]
    CC --"pack or individual .frag files"--> Disk
```

## Shared Memory Layout

The segment begins with a 256-byte header followed by N command slots and a data arena.

| Offset | Size | Field |
|--------|------|-------|
| 0 | 8 | Magic: `0x4D44425F5348454D` ("MDB\_SHEM") |
| 8 | 4 | Version: 1 |
| 12 | 4 | CompressionMode (0=SERVER\_SIDE, 1=CLIENT\_SIDE) |
| 16 | 4 | RowsPerFragment |
| 20 | 4 | CommandSlots |
| 24 | 8 | ArenaSize |
| 32 | 8 | ArenaOffset (absolute from segment start) |
| 40 | 4 | StructuredSupport: 1 if structured fragments enabled |
| 44 | 4 | (reserved) |
| 48 | 4 | DataTypesSupport: 1 if type validation enabled |
| 52–255 | 204 | Reserved |
| 256 | N × 512 | Command Slots |
| ArenaOffset | M | Data Arena |

**Command Slot (512 bytes)**:

| Offset | Size | Field |
|--------|------|-------|
| +0 | 4 | status: FREE=0 PENDING=1 IN\_PROGRESS=2 DONE=3 ERROR=4 |
| +4 | 4 | commandType: LOAD=0 SAVE=1 DELETE=2 EXISTS=3 SHUTDOWN=4 COMMIT\_TX=5 ROLLBACK\_TX=6 SEARCH\_FRAGMENTS=7 CAPABILITIES=8 VALIDATE\_TX=9 |
| +8 | 8 | dataOffset — absolute byte offset into data arena |
| +16 | 8 | dataSize — byte count of data in arena |
| +24 | 8 | originalSize — uncompressed size (CLIENT\_SIDE mode on load) |
| +32 | 4 | errorCode |
| +36 | 1 | resultBool — result of EXISTS |
| +37 | 3 | padding |
| +40 | 64 | snapshot (null-terminated UTF-8) |
| +104 | 64 | namespace |
| +168 | 64 | table |
| +232 | 64 | column |
| +296 | 4 | fragmentId |
| +300 | 4 | algorithm: LZ4=0 SNAPPY=1 ZSTD=2 |
| +304 | 208 | padding — total 512 bytes |

## Fragment Addressing

Each fragment is stored as a file using the naming convention:
```
<basePath>/<snapshot>/<namespace>/<table>/<column>/<fragmentId>.frag
```
- Live data (no snapshot) uses `_live` as the snapshot directory component.
- Example: `/var/mdb/_live/home/calendar/startDate/0.frag`

## Key Abstractions

### FragmentRegistry (mdb-core)
Thread-safe in-memory map from `(snapshot, namespace, table, column)` → `List<Integer>` (fragment indices).
Drives `ColumnDataManager.readColumn` and is updated by `writeColumn` and `deleteColumn`.

### DatabaseImpl (mdb-core)
Owns three registries (namespace, snapshot, fragment) and one `ColumnDataManager`. Delegates all
persistence to the injected `FragmentStore`. Snapshot creation copies fragment registry entries
without touching data files.

### ShmemLayout + CommandSlot (mdb-shmem)
`ShmemLayout` is a constants-only class defining every byte offset in the shared memory segment.
`CommandSlot` wraps a `ByteBuffer` positioned at a slot and provides typed get/set accessors.
**These must be kept in sync with `native/include/shmem_layout.h`.**

### C++ FragmentStore
Uses `std::filesystem` for directory creation and file I/O. Path construction mirrors Java's
`FragmentId.toPath()`.

### C++ Compressor
Supports LZ4 and ZSTD (with identity fallback). Prepends a 4-byte little-endian original-size
header to the compressed payload, matching the Java-side codecs' format so the two sides can
interoperate when one side compresses and the other decompresses.

## Thread Safety Model

- **mdb-core**: `FragmentRegistry`, `NamespaceRegistry`, `SnapshotRegistry` use `ConcurrentHashMap`
  and `CopyOnWriteArrayList`. `DatabaseImpl` is safe for concurrent reads; write operations should
  be coordinated at the application level.
- **mdb-jni**: Each JNI call is self-contained. The underlying C++ `FragmentStore` uses the
  filesystem's atomic guarantees; concurrent saves to the same file should be serialized by the caller.
- **mdb-ipc**: `ShmemFragmentStore` uses a `synchronized` slot pool with spin-wait. Multiple Java
  threads can issue concurrent operations; each acquires a distinct command slot.
- **mdb-server (C++)**: Single-threaded command loop. For multi-threaded C++ server, slots would need
  per-slot mutexes.

## Key Design Decisions

| Decision | Rationale |
|----------|-----------|
| Fragment addressing includes snapshot | Enables snapshot isolation without copying data files; snapshot = pointer to existing files |
| `_live` as live-data snapshot component | Avoids empty-string in paths, consistent with the C++ side |
| Polling synchronization for shmem slots | Simpler than semaphores; low latency (µs spin) acceptable for single-operation IPC |
| File-backed mmap instead of `shm_open` | `shm_open` objects are not filesystem-visible on macOS; file-backed mmap works identically on macOS and Linux |
| Per-slot `Object` locks in the Java shmem server | Avoids `Unsafe.compareAndSwapInt(null, addr)` which segfaults on OpenJDK 25 |
| 4-byte LE size prefix in the compression wire format | Either side (Java or C++) can decompress regardless of who compressed |
| `_temp` namespace skipped on commit and delta-push | Transaction code can accumulate join spill data without polluting live storage |
| Two-layer temp-namespace defence | Remote filters before push; master filters on receive — defense in depth |
| Optimistic concurrency with version counters | Lock-free reads; conflicts are rare in the column-partitioned write pattern |
| Separate `ConflictDetector` interface | Extension point for domain-specific merge logic (e.g. last-writer-wins for certain columns) |
| `CacheConfigConflictException` on a double write cache | Prevents silent double-flush bugs when decorating an already-cached store |
| DECIMAL stored as a scaled long | Deterministic ordering for range queries; no floating-point drift |
| Exceptions in `mdb-api` | Consumers need to catch them without depending on implementation modules |
| Compression excluded from `mdb-api`/`mdb-core` | All compression runs at the integration boundary (JNI, IPC, or Java server) |
| shmem layout duplicated in Java and C++ | Keeps the build simple (no shared-source generation); `ShmemLayoutTest` is the canonical guard |

## Known Issues and Open Questions

1. **Deprecated nibble aliases in `StructuredFragmentMeta`** — `FLAG_MODIFIED = 0x0B`
   (`FLAG_HAS_VALUE | MODIFIED_BIT_NIBBLE`), `FLAG_NULL_VALUE`, and `FLAG_NOT_CHANGED` predate the
   nibble-flag layout and cause confusion. Remove the deprecated aliases in the next breaking
   release.
2. **No enumeration of reserved snapshot-name prefixes** — `_live`, `_temp`, and `_tx_` are
   reserved conventions, but a user-supplied snapshot name can collide with them. Document the
   reserved prefixes in `MdbConfig` / `TemporaryNamespace` and add a `SnapshotName.validate()`
   utility.
3. **`ColumnDataManager.writeColumn` int loop counter** — the fragment loop uses `int` while
   `FragmentId` uses `long`; the loop silently overflows beyond ~2 billion fragments. Change the
   loop variable to `long`.
4. **`TransactionalFragmentStore` is not thread-safe, undocumented** — the `volatile currentTx`
   field allows a race if one instance is shared across threads. Add a thread-safety warning to
   the Javadoc (design: one store instance per thread).
5. **Pack files use a flat temp directory** — `CachingFragmentStore` writes pack files with a
   timestamp name, not the fragment path structure, which makes vacuum cleanup hard to scope to a
   namespace/table. Mirror the fragment path structure in pack-file naming.
6. **Hard-coded coordination port offset** — `coordPort = dataPort + 1` cannot be overridden; add
   an explicit `coordPort` field to `NodeDescriptor` (defaulting to `dataPort + 1`).
7. **Row IDs go stale after vacuum** — vacuum renumbers fragment IDs but there is no invalidation
   mechanism for externally cached row IDs (sql bridge). Expose a `VacuumResult` carrying the
   old → new fragment-ID remapping, or document that all cached row IDs must be discarded after
   vacuum.
8. **Delta chains are bounded by the filesystem name limit** — `commitDelta` names the result
   `_delta_<uuid8>_of_<base>`, so each chained level adds 19 characters to the snapshot
   directory name; on a 255-byte name limit the chain breaks at ~13 levels
   (`java.nio.file.FileSystemException: File name too long`). The materialization-cost benchmark
   is therefore capped at depth 10. Shorten the per-level prefix (e.g. hash-only names with the
   chain in `_delta_meta.json`) if deep chains become a requirement.

## Extension Points

| Extension point | How to extend |
|----------------|--------------|
| New compression algorithm | Implement `CompressionCodec`; add to `CompressionAlgorithm` enum and `CompressionCodecFactory` |
| Custom fragment store | Implement `FragmentStore`; inject into `DatabaseImpl` |
| New IPC transport | Implement `FragmentStore` backed by sockets, pipes, etc. |
| Persistent schema | Add a `SchemaSerializer` that reads/writes registry state to disk |

## Structured Fragments

A **structured fragment** carries enriched metadata alongside its data: min/max values for
range-based pruning, per-row state flags, and change counts. The wire format places a fixed
header (magic + metadata) before the raw data bytes.

### Wire Format

```
[8 bytes]  STRUCT_MAGIC = 0x4642445F42444D53 ("SMDB_FBD" LE)
[4 bytes]  header_size  (LE int32, bytes of header that follow — NOT including these 12 bytes)
[4 bytes]  min_size; [min_size bytes] min_value
[4 bytes]  max_size; [max_size bytes] max_value
[8×5 bytes] count_all, count_inserted, count_modified, count_deleted, count_upserted (LE int64)
[4 bytes]  state (0=NEW, 1=PARTIAL, 2=DELETED)
[8 bytes]  last_change_ms (LE int64)
[4 bytes]  row_flags_size; [row_flags_size bytes] row_flags (4 bits per row, 2 per byte)
[remaining bytes] fragment data
```

Files with this magic are stored as `.sfrag`; plain files use `.frag`.
Servers detect the magic and try `.sfrag` first on load.

### Structured-Aware Compression

Only the data portion (after the fixed header) is compressed. The header is always stored
uncompressed so servers can read min/max without decompression. `StructuredPayload.split()`
separates header and data; `SplitView.reassemble()` joins them after (de)compression.

### Fragment Range Search

`CMD_SEARCH_FRAGMENTS = 7` triggers server-side scanning of `.sfrag` files for fragments
whose min/max range satisfies the requested `FragmentSearchOp` against one or more columns.
Results across multiple columns are intersected (AND semantics).

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server
    participant FS as FileFragmentStore
    C->>S: CMD_SEARCH_FRAGMENTS(snapshot, ns, table, columns, op, value1, value2)
    S->>FS: searchFragments(...)
    FS->>FS: scan .sfrag files, read min/max header
    FS->>FS: apply matchOp, intersect columns
    FS-->>S: List<Long> matching IDs
    S-->>C: response (IDs as LE int64 array)
```

### Capability Advertisement

`CMD_CAPABILITIES = 8` returns a bitmask. Bit 0 (`CAP_STRUCTURED = 0x01`) indicates the server
supports structured fragments. Clients probe on connect; if the server does not support it,
structured encoding is disabled for that connection.

Shmem servers write `HEADER_STRUCTURED_SUPPORT = 1` at slot offset 40 during `initialize()`.
Clients read this field before the first operation.

## Column Type System and Validation

Typed tables have a schema file stored at:
```
<basePath>/<snapshot>/<namespace>/<table>/_schema.json
```
Live data uses `_live` as the snapshot directory component. The schema contains a JSON array of `ColumnDescriptor` objects with type, nullability, range, length and reference constraints.

### Type Validation Flow

Validation runs automatically on `COMMIT_TX` when a `TableDescriptorStore` is wired in:

```mermaid
sequenceDiagram
    participant C as Client
    participant TM as TransactionManagerImpl
    participant TDS as TableDescriptorStore
    participant TV as TypeValidator
    C->>TM: commit(txSnapshot, targetSnapshot)
    TM->>TM: check version conflicts
    TM->>TDS: load(txSnapshot, ns, table)
    TDS-->>TM: TableDescriptor (or null)
    alt descriptor found
        TM->>TV: validateFragment(data, descriptor)
        TV-->>TM: ValidationReport
        alt report.passed == false
            TM-->>C: TypeValidationException(report)
        end
    end
    TM->>TM: merge snapshot files
    TM-->>C: success
```

### Validate-Only Command

`CMD_VALIDATE_TX = 9` performs validation without committing. The server responds with a JSON body:
```json
{"passed": true, "errors": []}
```
On failure each error carries `rowIndex`, `columnName`, `fragmentPath`, and `message`.

### Capability Bits

| Bit | Constant | Meaning |
|-----|----------|---------|
| 0 | `CAP_STRUCTURED = 0x01` | Server supports structured fragments |
| 1 | `CAP_DATA_TYPES = 0x02` | Server supports type validation |

### Comparable Value Encoding

Column min/max values in `StructuredFragmentMeta` are stored using a comparable binary encoding so byte-array comparison yields the same ordering as the natural type order:

| Type | Encoding |
|------|----------|
| BOOLEAN | 1 byte: 0x00=false, 0x01=true |
| BYTE | 1 byte two's complement |
| CHAR | 2 bytes BE unsigned |
| INT | 4 bytes BE, XOR 0x80000000 |
| LONG / REFERENCE | 8 bytes BE, XOR 0x8000000000000000 |
| DOUBLE | 8 bytes IEEE 754 with sign-aware bit flip |
| TEXT | Raw UTF-8 bytes |
| BYTE\_ARRAY | Raw bytes |

### Typed Fragment Data Layout

Fragment data for typed columns uses:
- **Fixed-size types** (BYTE, CHAR, INT, LONG, DOUBLE, BOOLEAN, REFERENCE): `[1-byte flag][N-byte encoded value]` per row.
- **Variable-size types** (TEXT, BYTE\_ARRAY): `[4-byte LE count N][N × 4-byte LE offsets][entries: flag(1) + len(4) + bytes]`.

Flag byte values: 0 = absent, 1 = null, 2 = has value.
