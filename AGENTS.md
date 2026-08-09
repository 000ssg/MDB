# MDB — Development Guide

## Project Purpose
Column-store DBMS with a Java logical layer and C++ storage layer communicating via shared memory.

## Key Interfaces

| Interface / Class | Module | Role |
|-------------------|--------|------|
| `FragmentStore` | mdb-api | Persistence abstraction: save/load/delete/exists |
| `CompressionCodec` | mdb-api | Compress/decompress byte arrays |
| `DatabaseStructure` | mdb-api | Read-only schema view |
| `DatabaseImpl` | mdb-core | Top-level DB manager |
| `ColumnDataManager` | mdb-core | Fragment-level read/write |
| `DbScanner` | mdb-core | Full DB structure walk |
| `FragmentRegistry` | mdb-core | Thread-safe fragment existence tracker |
| `ShmemLayout` | mdb-shmem | Shared memory byte offsets (mirrors C++ `shmem_layout.h`) |
| `CommandSlot` | mdb-shmem | ByteBuffer-based slot encoder/decoder |
| `JniFragmentStore` | mdb-jni | JNI-backed FragmentStore |
| `MdbNative` | mdb-jni | Static native method declarations |
| `ShmemFragmentStore` | mdb-ipc | IPC-backed FragmentStore |
| `ShmemChannel` | mdb-ipc | Shared memory segment mapping |
| `ShmemServerProcess` | mdb-ipc | Manages C++ daemon lifecycle |
| `CachingFragmentStore` | mdb-cache | Write queue + read cache decorator for any FragmentStore |
| `CacheConfig` | mdb-cache | Immutable configuration record for the cache layer |
| `PackFileWriter` / `PackFileReader` | mdb-cache | Write/read multi-fragment `.pack` files |
| `CachingFragmentStore` (C++) | native | C++ write-behind + read-LRU cache wrapping `FileFragmentStore`; same semantics as Java |
| `CacheConfig` (C++) | native | C++ struct mirroring Java `CacheConfig`; configured via CLI flags |
| `FileFragmentStore` (C++) | native | Concrete file-backed `FragmentStore` implementation (previously named `FragmentStore`) |
| `PackIndex` | mdb-cache | In-memory map: fragment path → pack file location |
| `JavaMdbServer` | mdb-server-java | Pure Java drop-in for the C++ mdb-server process |
| `JavaShmemServer` | mdb-server-java | Shmem worker using MappedByteBuffer + per-slot locks |
| `JavaTcpServer` / `JavaUdpServer` | mdb-server-java | TCP/UDP socket handlers (same wire format as C++); returns error 99 for distributed commands 20-29 |
| `FileFragmentStore` | mdb-server-java | Pure Java atomic file I/O (write-to-tmp-then-rename) |
| `JavaMdbServerThread` | mdb-server-java | In-process server thread for integration tests |
| `PartialFragmentPayload` | mdb-server-java | Binary serialization/deserialization of `.pfrag` partial fragment files; `PFRAG_MAGIC = 0x47415246_50424D4CL` |
| `PartialFragmentDecider` | mdb-server-java | Decides whether partial encoding is preferable; `PARTIAL_THRESHOLD = 0.25` (< 25% of rows modified) |
| `UdpFragmentStore` | mdb-server-java | UDP-backed FragmentStore with sparse optimization for partial fragments |
| `RowStore` | sql/api | Row-oriented CRUD over columnar storage; maps `long rowId` ↔ (fragmentId, rowIndex) |
| `SchemaView` | sql/api | Read-only metadata view: namespaces, tables, columns from TableDescriptorStore |
| `SchemaEditor` | sql/api | DDL operations: createTable, addColumn, dropColumn, renameColumn, dropTable |
| `SqlTypeRegistry` | sql/api | SQL DDL type string ↔ ColumnDescriptor mapping |
| `StreamIngester` | sql/api | Append-only buffered event ingest with auto-flush |
| `ColumnStoreRowStore` | sql/core | Implements RowStore over FragmentStore + ColumnValueEncoder |
| `MdbSchemaView` / `MdbSchemaEditor` | sql/core | SchemaView/Editor backed by TableDescriptorStore + filesystem walk |
| `DefaultSqlTypeRegistry` | sql/core | Full SQL→MDB type mapping (INTEGER, DECIMAL, TIMESTAMP, BLOB, etc.) |
| `BufferingStreamIngester` | sql/core | Per-table lock; auto-flush at rowsPerFragment; prepends _ts column |
| `SchemaChangePublisher` | sql/server | Wraps SchemaEditor; fires change events to registered listeners |
| `RowIdEncoder` | sql/server | encode/decode rowId ↔ (fragmentId, rowIndex, rowBits) |
| `NodeDescriptor` | mdb-distributed/api | Descriptor for a cluster node (nodeId, host, port, role, status) |
| `DistributedConfig` | mdb-distributed/api | ClusterConfig backed by a static node list; provides localNode/masterNode/allNodes |
| `MasterCoordinator` | mdb-distributed/core | Runs on master: receives delta pushes, merges, broadcasts CMD_SYNC_NOTIFY |
| `RemoteFragmentStore` | mdb-distributed/core | Remote-side FragmentStore that pushes commitDelta to master via MasterChannel |
| `MasterChannel` | mdb-distributed/core | Persistent TCP client from remote to master's coordination port; synchronized pushDelta |
| `DistributedMdbServer` | mdb-distributed/server | Top-level orchestrator; starts master (with RemoteNodeAcceptor) or remote mode |
| `RemoteNodeAcceptor` | mdb-distributed/server | Master-side server on coordPort (dataPort+1); handles CMD_NODE_READY/PUSH_DELTA; full 2PC (PREPARE_TX/COMMIT_PREPARED/ABORT_PREPARED); peer broadcast of CMD_SYNC_NOTIFY |
| `StatsRegistry` | mdb-stat/api | Interface for server/tx/node-level counters; NoOp default, full impl via DefaultStatsRegistry |
| `InstrumentedFragmentStore` | mdb-stat/core | Decorator wrapping any FragmentStore; increments StatsRegistry on every op |

## Server Variants

All server variants expose the same data-path commands (0-16). Distributed commands (20-29) are
handled only by the dedicated coordination servers (`DistributedServer` in C++,
`RemoteNodeAcceptor` in Java). Non-distributed servers return error code 99 for any command
in the 20-29 range.

| Variant                | Transport           | Commands | Notes                                      |
|------------------------|---------------------|----------|--------------------------------------------|
| C++ `SocketServer`     | TCP + UDP           | 0-16     | Returns 99 for 20-29                       |
| C++ `ShmemServer`      | Shared memory       | 0-16     | Slot protocol; returns 99 for 20-29        |
| C++ `DistributedServer`| TCP `--coord-port`  | 20-29    | 2PC, `CMD_SYNC_NOTIFY` peer broadcast; `clientFds_` tracks connected remotes |
| Java `JavaMdbServer`   | TCP + UDP + Shmem   | 0-16     | Returns 99 for 20-29                       |
| Java `RemoteNodeAcceptor`| TCP `coordPort`   | 20-29    | Full 2PC, peer stream broadcast            |

See `docs/DISTRIBUTED.md` for the full command reference (20-29) and protocol flow diagrams.

## Partial Fragments

A **partial fragment** (`.pfrag`) encodes only the modified rows of a full fragment, using a
row-index array to map each partial entry back to its position in the full fragment.

- **Magic**: `PFRAG_MAGIC = 0x47415246_50424D4CL` (Java) / `PFRAG_MAGIC` in `fragment_flags.h` (C++)
- **Threshold**: `PartialFragmentDecider.PARTIAL_THRESHOLD = 0.25` — partial encoding is chosen when fewer than 25% of rows were modified.
- **Used by**: `DeltaPushProtocol.writeDelta()` (Java); `DistributedServer` (C++)
- **Merge**: `FileFragmentStore.mergePartialIntoFull()` applies partial entries at the correct row offsets and writes a full `.sfrag`. Partial files are never persisted permanently.
- **Wire**: transmitted in the binary delta payload where normal fragment bytes would appear; receivers detect the `PFRAG_MAGIC` header and invoke the merge path.

See `docs/FRAGMENT_FORMAT.md` — Partial fragments section for the full binary layout.

## C++ Build

```bash
cd native && mkdir -p build && cd build
cmake .. -DCMAKE_BUILD_TYPE=Release
make -j4
```

Outputs: `libmdb_jni.dylib` (macOS) / `libmdb_jni.so` (Linux), `mdb-server`.

`distributed_server.cpp` is compiled into the `mdb-server` binary and activated when the
`--coord-port` flag is supplied at startup.

## JNI Header Generation

If `MdbNative.java` changes, regenerate the JNI header:
```bash
javac -h native/include mdb-jni/src/main/java/ssg/mdb/jni/MdbNative.java
```
Then rebuild the native library.

## Critical Layout Constraint
`ShmemLayout.java` and `native/include/shmem_layout.h` **must remain identical**. Any change to slot offsets, field sizes, or the magic value requires updating both files simultaneously.

## Running Integration Tests

```bash
# JNI
mvn test -pl mdb-jni -Dmdb.integration=true \
    -Dmdb.native.path=$(pwd)/native/build/libmdb_jni.dylib

# IPC
mvn test -pl mdb-ipc -Dmdb.integration=true \
    -Dmdb.server.path=$(pwd)/native/build/mdb-server
```

## macOS Runtime Notes

### Shared memory: file-backed mmap, not POSIX shm_open

On macOS, `shm_open(2)` creates `PSXSHM` kernel objects that are **not filesystem-visible**.
They cannot be opened via `RandomAccessFile`. The entire IPC shared memory mechanism uses a
plain file in `/tmp` instead:

- C++ server: `::open(path, O_CREAT|O_RDWR)` + `ftruncate` + `mmap(MAP_SHARED)`
- Java: `RandomAccessFile(path, "rw")` + `FileChannel.map(READ_WRITE, 0, size)`

`MdbConfig.shmemName()` must be a full file path (e.g. `/tmp/mdb_shmem`). Integration tests
use a pid-suffixed path to allow parallel test runs: `/tmp/mdb_test_shmem_<pid>`.

This approach works on both macOS and Linux.

### Java 21 native access warning

Loading the JNI library emits a `WARNING: A restricted method ... has been called` on Java 21.
Not a runtime error. Suppress with `--enable-native-access=ALL-UNNAMED` JVM argument.

## Java Server Notes

### MappedByteBuffer direct memory access

`JavaShmemServer` uses `MappedByteBuffer` (absolute `get/put` methods) plus per-slot
`Object` locks for CAS-like PENDING→IN_PROGRESS slot claiming. This avoids `sun.misc.Unsafe`
absolute address access, which crashes with SIGSEGV on OpenJDK 25 (and may be unstable on
other versions). The slot-lock approach is portable across all JVM versions.

If you need true lock-free CAS for high-concurrency scenarios, consider using
`VarHandle` with a `ByteBuffer` view (Java 9+). Using `Unsafe.compareAndSwapInt(null, addr, ...)`
with a raw address from `DirectBuffer.address()` is **not recommended** — it can SIGSEGV.

### Running the Java Server

```bash
java -jar mdb-server-java/target/mdb-server-java-0.1.0-SNAPSHOT.jar \
    --shmem /tmp/mdb_shmem \
    --base /data/mdb \
    --tcp-port 9999
```

No `--add-opens` flags are required. The server uses `MappedByteBuffer` via standard Java APIs.

## Coding Conventions
- No compression logic in `mdb-core` or `mdb-api` — they deal with raw bytes only.
- `DatabaseImpl` creates snapshots by copying `FragmentRegistry` entries; actual data copying (if needed) is the caller's responsibility.
- C++ code uses C++20 `std::filesystem` for all path operations.
- Integration test classes are annotated `@EnabledIfSystemProperty(named="mdb.integration", matches="true")` — they never run in CI without explicit opt-in.

---

# Testing Guidelines for CI Reliability

## Anti-Patterns to Avoid

### 1. Fixed Thread.sleep() Without Latch Verification ❌
**Never use:** `Thread.sleep(N)` as the primary mechanism to wait for async operations on CI runners.

**Always use:** CountDownLatch with generous timeouts + latch verification AFTER the operation.

### 2. Insufficient Polling Timeouts ❌
**Never use:** Fixed timeouts < 5 seconds for operations involving network I/O or executor scheduling on CI runners.

**Always use:** Minimum 5 seconds for simple operations, 10 seconds for server-side processing. Poll every 50ms.

### 3. Warmup Requests for Subscription Readiness ❌
**Never use:** Extra "warmup" requests before real test operations.

**Always use:** Dedicated subscription callback or health check endpoint that signals actual readiness.

## Pre-Approved Build Commands

**Maven:**
```bash
mvn clean install
```

**Gradle (full test suite):**
```bash
./gradlew test
```

### Structural Rules

1. **Never remove parent references** from child modules — they ensure inheritance from the correct parent POM hierarchy.
2. **Root POM groupId is ssg** — all child module dependency declarations must use this groupId.
3. **Native library constraint**: `ShmemLayout.java` and `native/include/shmem_layout.h` must remain identical.
4. **Integration tests** are gated via `@EnabledIfSystemProperty` — they never run in CI without explicit opt-in.

### Final Verification Protocol (MUST run before reporting "verified")

**Before any PR, run BOTH build systems:**

1. **Maven:** `mvn clean test`
2. **Gradle:** `./gradlew clean test --rerun-tasks`

**NEVER report "verified" without explicitly running BOTH Maven and Gradle clean test commands.**

---

## Documentation & Graphics Guidelines

### Mermaid Graphics (REQUIRED)
Always use Mermaid diagrams instead of ASCII graphics. Use Mermaid `graph TD` or `graph LR` for architecture diagrams. Use Mermaid sequence diagrams for protocol flows.

### Documentation Update Checklist
Before committing changes that affect code structure:
1. Update README.md: module descriptions, build instructions
2. Update module docs — if the module's public API changed
3. Update AGENTS.md: add any new structural rules or build system changes
