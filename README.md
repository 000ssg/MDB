# MDB — Java + C++ Column-Store DBMS

[![Java](https://img.shields.io/badge/Java-25-orange.svg)]()
[![Maven](https://img.shields.io/badge/Maven-3.9+-blue.svg)]()
[![Gradle](https://img.shields.io/badge/Gradle-9.6.1-green.svg)]()
[![C++](https://img.shields.io/badge/C++-20-purple.svg)]()
[![CMake](https://img.shields.io/badge/CMake-3.20+-lightgrey.svg)]()
[![Tests](https://img.shields.io/badge/Java_tests-462-brightgreen.svg)]()
[![Version](https://img.shields.io/badge/Version-0.3.0-SNAPSHOT-blue.svg)]()
[![C++ Tests](https://img.shields.io/badge/C++_tests-58-brightgreen.svg)]()

Column-store database engine where Java owns the logical database structure and C++ handles
fragment persistence — connected either in-process via JNI or across processes via shared memory.

## Table of Contents

- [Architecture](#architecture)
- [Modules](#modules)
- [Quick Start](#quick-start)
- [Building](#building)
- [Running Tests](#running-tests)
- [Integration Modes](#integration-modes)
- [Compression Modes](#compression-modes)
- [Database Concepts](#database-concepts)
- [Documentation](#documentation)

## Architecture

```mermaid
graph TD
    subgraph Java
        API[mdb-api<br/>interfaces · value types · enums]
        CORE[mdb-core<br/>DatabaseImpl · Schema Registries · DbScanner]
        SHMEM[mdb-shmem<br/>Shared Memory Protocol Codec]
        COMP[mdb-compression<br/>LZ4 · Snappy · ZSTD]
        JNI[mdb-jni<br/>JniFragmentStore · MdbNative]
        IPC[mdb-ipc<br/>ShmemFragmentStore · ShmemChannel]
    end

    subgraph Native
        LIBJNI[libmdb_jni<br/>JNI bridge]
        SERVER[mdb-server<br/>IPC daemon]
    end

    CORE --> API
    JNI --> API
    JNI --> SHMEM
    JNI --> COMP
    JNI --> CORE
    IPC --> API
    IPC --> SHMEM
    IPC --> COMP
    IPC --> CORE

    JNI --JNI calls--> LIBJNI
    IPC --shared memory--> SERVER
```

## Modules

| Module | Artifact | Description |
|--------|----------|-------------|
| `mdb-api` | `ssg:mdb-api` | Core interfaces: `FragmentStore`, `CompressionCodec`, `DatabaseStructure`; value types: `Fragment`, `FragmentId`, `MdbConfig`; enums and exceptions |
| `mdb-core` | `ssg:mdb-core` | Logical database structure manager: schema registries, fragment registry, snapshot management, column data manager, DB scanner |
| `mdb-shmem` | `ssg:mdb-shmem` | Shared memory protocol: layout constants, command slot encoder/decoder |
| `mdb-compression` | `ssg:mdb-compression` | Java-side compression codecs: LZ4, Snappy, ZSTD with factory |
| `mdb-jni` | `ssg:mdb-jni` | JNI bridge to C++ fragment store; native library loader |
| `mdb-ipc` | `ssg:mdb-ipc` | Two-process shared memory IPC client; C++ server process lifecycle |
| `mdb-cache` | `ssg:mdb-cache` | Write-behind queue, read LRU cache, and pack-file support for any `FragmentStore` |
| `mdb-tx` | `ssg:mdb-tx` | Optimistic-concurrency transaction manager with snapshot isolation and conflict detection |
| `mdb-server-java` | `ssg:mdb-server-java` | Pure Java drop-in for the C++ `mdb-server`: shmem + TCP + UDP with integrated caching |
| `sql/api` | `ssg:sql-api` | SQL engine bridge contracts: `RowStore`, `SchemaView/Editor`, `SqlTypeRegistry`, `StreamIngester` |
| `sql/core` | `ssg:sql-core` | Bridge implementations: `ColumnStoreRowStore`, schema view/editor, type registry, buffered ingest |
| `sql/server` | `ssg:sql-server` | Server-side SQL utilities: `SchemaChangePublisher`, `RowIdEncoder` |
| `mdb-stat` | `ssg:mdb-stat` | Optional statistics layer; in-memory counters at server, transaction, and per-node granularity |
| `mdb-distributed` | `ssg:mdb-distributed` | Optional distributed deployment; master/remote roles; optimistic delta-push commit; 2PC option |

## Quick Start

### Create and scan a database (using in-memory store for testing)

```java
// Use InMemoryFragmentStore (or JniFragmentStore / ShmemFragmentStore)
var config = MdbConfig.defaults("/var/mdb/data");
var db = new DatabaseImpl(store, config);

// Build schema
db.createNamespace("home");
db.createTable("home", "calendar");
db.createColumn("home", "calendar", "startDate");

// Write column data (4 bytes per row, 1 fragment = 65535 rows)
byte[] dates = new byte[65535 * 4];
db.columnDataManager().writeColumn("home", "calendar", "startDate", dates, 4);

// Create a snapshot
db.createSnapshot("backup-2024");

// Scan the full database
DbScanResult scan = db.scanner().scan();
scan.namespaces().forEach(ns -> System.out.println("namespace: " + ns.name()));

// Drop the database
db.dropDatabase();
```

### Use with JNI (in-process C++)

```java
// Requires: native/ built with CMake, -Dmdb.native.path=/path/to/libmdb_jni.dylib
var config = MdbConfig.defaults("/var/mdb/data")
        .withCompressionMode(CompressionMode.SERVER_SIDE);
var store = new JniFragmentStore(config);
var db = new DatabaseImpl(store, config);
```

### Use with shared memory IPC (two-process)

```java
// Start C++ server: ./mdb-server --shmem /mdb_shmem --base /var/mdb/data
var config = new MdbConfig(65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
        IntegrationMode.SHARED_MEMORY_IPC, "/mdb_shmem", 256*1024*1024L, 16, "/var/mdb/data");

long totalSize = ShmemLayout.HEADER_SIZE +
        (long) config.commandSlots() * ShmemLayout.SLOT_SIZE + config.arenaSize();
var channel = new ShmemChannel(config.shmemName(), totalSize);
var store = new ShmemFragmentStore(channel, config);
var db = new DatabaseImpl(store, config);
```

## Usage Guide

A progressive tutorial from the simplest possible usage to a full CRM scenario.

### Level 1 — Plain fragments (no types, no transactions)

Start the Java server in-process and save/load a raw byte-array fragment.

```java
// Start server in-process (for tests/demos)
JavaMdbServer server = JavaMdbServer.builder()
    .shmemPath("/tmp/mdb_demo")
    .basePath("/tmp/mdb_data")
    .build();
server.start();

// Connect a shmem client
long shmemSize = ShmemLayout.HEADER_SIZE + 32 * ShmemLayout.SLOT_SIZE + 64 * 1024 * 1024;
ShmemChannel channel = new ShmemChannel("/tmp/mdb_demo", shmemSize);
ShmemFragmentStore store = new ShmemFragmentStore(channel, MdbConfig.defaults("/tmp/mdb_data"));

// Save a fragment
FragmentId id = new FragmentId("_live", "demo", "contacts", "name", 1L);
store.save(Fragment.uncompressed(id, "Alice".getBytes(UTF_8)));

// Load it back
Fragment f = store.load(id);
System.out.println(new String(f.data(), UTF_8)); // Alice

// Check existence and delete
System.out.println(store.exists(id)); // true
store.delete(id);
System.out.println(store.exists(id)); // false
```

For a complete runnable example, see `doc/samples/Level1_PlainFragments.java`.

### Level 2 — Structured fragments (min/max, row counts, row flags)

Attach metadata so the server can answer range-search queries without loading data.

```java
// Build metadata describing the fragment's value range and row count
StructuredFragmentMeta meta = new StructuredFragmentMeta(
    encodeMinValue(100L), encodeMaxValue(999L),
    /*rowCount*/ 500, /*nonNullCount*/ 500, /*minRowIdx*/ 0, /*maxRowIdx*/ 499,
    /*nullRowFlags*/ 0, StructuredFragmentMeta.FragmentState.NEW,
    System.currentTimeMillis(), /*sortOrder*/ null);

store.save(Fragment.structured(id, data, meta));

// Search: which fragments contain values in [200, 400]?
FragmentSearchRequest req = new FragmentSearchRequest("_live", "demo", "contacts",
    List.of("id"), FragmentSearchOp.IN_RANGE,
    encodeMinValue(200L), encodeMaxValue(400L));
List<Long> fragmentIds = store.searchFragments(req);
```

For a complete runnable example, see `doc/samples/Level2_StructuredFragments.java`.

### Level 3 — Transactions (optimistic concurrency)

Snapshot isolation with conflict detection on commit.

```java
// Begin a transaction: writes go to an isolated snapshot
ShmemServerTransactionManager txm = new ShmemServerTransactionManager(store, cfg);
TransactionHandle tx = txm.begin();

// Write inside the transaction snapshot
store.save(Fragment.uncompressed(id, data));  // goes to tx.snapshot()

// Commit: merges snapshot into _live, throws ConflictException on version conflict
try {
    tx.commit();
} catch (ConflictException e) {
    tx.rollback(); // clean up the snapshot
}
```

For a complete runnable example, see `doc/samples/Level3_Transactions.java`.

### Level 4 — Column types and table descriptors

Define a typed schema; the server validates fragments on commit.

```java
// Define a table: id (LONG, not null) + name (TEXT, max 100 chars) + orgId (REFERENCE)
TableDescriptor td = new TableDescriptor("contacts", List.of(
    new ColumnDescriptor("id",    ColumnType.LONG, false, null, null, null),
    new ColumnDescriptor("name",  ColumnType.TEXT, false, null, 100,  null),
    new ColumnDescriptor("orgId", ColumnType.REFERENCE, true, null, null, "organizations")));

// Save schema to disk (server loads on next restart or immediately if hot-loaded)
fileStore.tableDescriptorStore().save("demo", td);

// The server will reject null values for non-nullable columns on commit
```

For a complete runnable example, see `doc/samples/Level4_TypedColumns.java`.

### Level 5 — Full CRM example (self-referencing schema + concurrent writers)

```java
// Build an 8-table CRM schema
CrmSchemaBuilder schema = new CrmSchemaBuilder();
schema.buildAll(fileStore.tableDescriptorStore());

// Generate a dataset and write all fragments
CrmDataGenerator gen = new CrmDataGenerator(42L, CrmDataGenerator.DataSize.SMALL);
for (Fragment f : gen.generateOrganizations())  store.save(f);
for (Fragment f : gen.generateContacts(100))    store.save(f);
for (Fragment f : gen.generateDeals(500, 100))  store.save(f);

// Run concurrent updates from 2 threads, then query by name range
```

For the complete self-contained program, see `doc/samples/Level5_CrmDatabase.java`.

---

## Building

### Java

```bash
# Maven
mvn compile

# Gradle
./gradlew compileJava
```

### C++ (required for JNI and IPC integration tests)

```bash
# Install LZ4 and ZSTD (macOS)
brew install lz4 zstd

# Build
cd native && mkdir -p build && cd build
cmake .. -DCMAKE_BUILD_TYPE=Release
make -j$(nproc)
# Outputs: libmdb_jni.dylib, mdb-server
```

## Running Tests

### Java (pure-Java modules, no native required)

```bash
mvn test -pl mdb-api,mdb-shmem,mdb-compression,mdb-core
```

### Java integration tests (requires native build)

```bash
# JNI mode
mvn test -pl mdb-jni -Dmdb.integration=true \
    -Dmdb.native.path=/path/to/native/build/libmdb_jni.dylib

# IPC mode
mvn test -pl mdb-ipc -Dmdb.integration=true \
    -Dmdb.server.path=/path/to/native/build/mdb-server
```

### C++

```bash
cd native/build && ctest --output-on-failure
```

## Integration Modes

See [doc/DATA_FLOW.md](doc/DATA_FLOW.md) for detailed per-mode data flow with sequence diagrams.

| Mode | Class | C++ side | Synchronization |
|------|-------|----------|-----------------|
| **JNI** | `JniFragmentStore` | `libmdb_jni` (in-process) | Java monitors + C++ `std::mutex` |
| **Shared Memory IPC** | `ShmemFragmentStore` | `mdb-server` (separate process) | Slot status polling + POSIX semaphores |
| **Java Server** | `ShmemFragmentStore` | `mdb-server-java` (separate JVM process) | Same shmem protocol; no C++ toolchain needed |

## Server Comparison

Both server implementations (C++ `mdb-server` and Java `mdb-server-java`) expose identical commands over the same wire protocol.

| Feature | C++ server | Java server |
|---------|-----------|-------------|
| SAVE / LOAD / DELETE / EXISTS | Yes | Yes |
| COMMIT\_TX / ROLLBACK\_TX | Yes | Yes |
| SHUTDOWN command | Yes | Yes |
| CPP\_SIDE and JAVA\_SIDE compression | Yes | Yes |
| Write-behind cache (optional) | Yes (`--cache-write`) | Yes (`--cache-flush-size`) |
| Read LRU cache (optional) | Yes (`--cache-read`) | Yes (`--cache-read-max-entries`) |
| Pack file support | Yes | Yes |
| flushSnapshot before commit | Yes | Yes |
| TCP and UDP sockets | Yes | Yes |
| Structured fragments (`.sfrag`, min/max, row flags) | Yes | Yes |
| Server-side fragment range search (`CMD_SEARCH_FRAGMENTS`) | Yes | Yes |
| Capability advertisement (`CMD_CAPABILITIES`) | Yes | Yes |

## Compression Modes

| Mode | Who compresses | Shared memory content | C++ role |
|------|---------------|----------------------|----------|
| `SERVER_SIDE` | C++ | Uncompressed bytes | Compress on save, decompress on load |
| `CLIENT_SIDE` | Java | Compressed bytes | Opaque byte passthrough |

## Database Concepts

- **Fragment**: smallest unit of storage — up to `rowsPerFragment` rows (default 65535) of one column.
- **Fragment address**: `(snapshot, namespace, table, column, fragmentId)` — uniquely identifies a fragment.
- **File naming**: `<basePath>/<snapshot>/<namespace>/<table>/<column>/<fragmentId>.frag` (plain) or `.sfrag` (structured); live data uses `_live` as snapshot component.
- **Snapshot**: a named, immutable copy of the database state at a point in time. Snapshots share fragment metadata; data files are stored separately.
- **Namespace**: logical grouping of tables (e.g., `home`, `work`, `leisure`).

## Documentation

- [Architecture](doc/ARCHITECTURE.md) — goals, layered design, shared memory layout, design decisions, known issues
- [Compliance (index)](doc/COMPLIANCE.md) — per-module spec compliance: [server variants](mdb-server-java/doc/COMPLIANCE.md), [shmem layout](mdb-shmem/doc/COMPLIANCE.md), [distributed protocol](mdb-distributed/doc/COMPLIANCE.md)
- [Data Flow](doc/DATA_FLOW.md) — per-mode sequence diagrams for all 4 combinations
- [Fragment Format](doc/FRAGMENT_FORMAT.md) — binary layout of `.frag`/`.sfrag`/`.pfrag`/`.pack` files
- [Distributed Protocol](doc/DISTRIBUTED.md) — commands 20-29, wire format, 2PC flows, C++ vs Java master
- [Transactions](doc/TRANSACTIONS.md) — optimistic concurrency design
- [Caching](doc/CACHING.md) — write-behind + read LRU design
- [Documentation Principles](doc/DOCUMENTATION_PRINCIPLES.md) — doc tiering, ownership, and verification rules
- [Requirements](doc/REQUIREMENTS.md) — design decisions and requirement tracking (append-only)
- [Sample Programs](doc/samples/README.md) — runnable Level 1-5 tutorial programs
- [CLAUDE.md](CLAUDE.md) — development guide
- [Release Procedure](doc/RELEASE_PROCEDURE.md) — step-by-step guide for releasing new versions

### Module Documentation

| Module | README | Architecture |
|--------|--------|-------------|
| mdb-api | [README](mdb-api/README.md) | [Architecture](mdb-api/doc/ARCHITECTURE.md) |
| mdb-core | [README](mdb-core/README.md) | [Architecture](mdb-core/doc/ARCHITECTURE.md) |
| mdb-shmem | [README](mdb-shmem/README.md) | [Architecture](mdb-shmem/doc/ARCHITECTURE.md) + [Compliance](mdb-shmem/doc/COMPLIANCE.md) |
| mdb-compression | [README](mdb-compression/README.md) | [Architecture](mdb-compression/doc/ARCHITECTURE.md) |
| mdb-jni | [README](mdb-jni/README.md) | [Architecture](mdb-jni/doc/ARCHITECTURE.md) |
| mdb-ipc | [README](mdb-ipc/README.md) | [Architecture](mdb-ipc/doc/ARCHITECTURE.md) |
| mdb-cache | [README](mdb-cache/README.md) | [Architecture](mdb-cache/doc/ARCHITECTURE.md) |
| mdb-tx | [README](mdb-tx/README.md) | [Architecture](mdb-tx/doc/ARCHITECTURE.md) |
| mdb-server-java | [README](mdb-server-java/README.md) | [Architecture](mdb-server-java/doc/ARCHITECTURE.md) + [Compliance](mdb-server-java/doc/COMPLIANCE.md) |
| mdb-stat | [README](mdb-stat/README.md) | [Architecture](mdb-stat/doc/ARCHITECTURE.md) |
| mdb-distributed | [README](mdb-distributed/README.md) | [Architecture](mdb-distributed/doc/ARCHITECTURE.md) + [Compliance](mdb-distributed/doc/COMPLIANCE.md) |
| sql (aggregator) | [README](sql/README.md) | [Architecture](sql/doc/ARCHITECTURE.md) |
| mdb-demos | [README](mdb-demos/README.md) | [Architecture](mdb-demos/doc/ARCHITECTURE.md) |
| native (C++) | [README](native/README.md) | [Architecture](native/doc/ARCHITECTURE.md) |

Nested sub-modules (`sql/api`, `sql/core`, `sql/server`, `mdb-stat/api`,
`mdb-stat/core`, `mdb-distributed/api`, `mdb-distributed/core`,
`mdb-distributed/server`) carry README + AGENTS in their own directory; the
aggregator owns their `doc/` tier. The original SQL bridge extension plan is
[sql/doc/plans/MDB_EXTENSION.md](sql/doc/plans/MDB_EXTENSION.md).
