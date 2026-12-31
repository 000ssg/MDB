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

See [doc/DISTRIBUTED.md](doc/DISTRIBUTED.md) for the full command reference (20-29) and protocol flow diagrams.

## Partial Fragments

A **partial fragment** (`.pfrag`) encodes only the modified rows of a full fragment, using a
row-index array to map each partial entry back to its position in the full fragment.

- **Magic**: `PFRAG_MAGIC = 0x47415246_50424D4CL` (Java) / `PFRAG_MAGIC` in `fragment_flags.h` (C++)
- **Threshold**: `PartialFragmentDecider.PARTIAL_THRESHOLD = 0.25` — partial encoding is chosen when fewer than 25% of rows were modified.
- **Used by**: `DeltaPushProtocol.writeDelta()` (Java); `DistributedServer` (C++)
- **Merge**: `FileFragmentStore.mergePartialIntoFull()` applies partial entries at the correct row offsets and writes a full `.sfrag`. Partial files are never persisted permanently.
- **Wire**: transmitted in the binary delta payload where normal fragment bytes would appear; receivers detect the `PFRAG_MAGIC` header and invoke the merge path.

See [doc/FRAGMENT_FORMAT.md](doc/FRAGMENT_FORMAT.md) — Partial fragments section for the full binary layout.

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

Gated tests never run in the normal CI run. Both reactors run the SAME test
set in the normal run (dual-reactor consistency) and expose the same gated
opt-ins:

| Gate | Modules | Maven (gated run) | Gradle (gated run) |
|------|---------|-------------------|--------------------|
| `@Tag("integration")` | mdb-distributed/server (in-process Java cluster — no native build needed) | `mvn test -Pintegration` | `./gradlew test -PincludeIntegration=true` |
| `@EnabledIfSystemProperty("mdb.integration")` | mdb-jni, mdb-ipc, C++-variant cells | see below | see below |
| `@Tag("benchmark")` + `mdb.benchmark` | mdb-server-java (CrmBenchmarkTest) | `mvn test -Pbenchmark` | `./gradlew test -Pmdb.benchmark=true` (test heap: 2g default, `-PmdbTestHeap` override) |

```bash
# JNI (needs native build)
mvn test -pl mdb-jni -Dmdb.integration=true \
    -Dmdb.native.path=$(pwd)/native/build/libmdb_jni.dylib

# IPC (needs native build)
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

## Requirements Documentation

All requirements, design decisions, and their evolution MUST be tracked in the
requirements documents (append-only, commit-based).

**Ownership rule**:
- A change to a submodule MUST update THAT submodule's `doc/REQUIREMENTS.md`. A commit touching several submodules adds an entry to EACH affected submodule's `doc/REQUIREMENTS.md`, scoped to that module's own changes.
- Aggregator modules (`sql`, `mdb-stat`, `mdb-distributed`) own the `doc/` tier for their nested sub-modules — a change in `sql/core` is recorded in `sql/doc/REQUIREMENTS.md`.
- The top `doc/REQUIREMENTS.md` entry for a commit keeps only the summary plus REFERENCES to the submodule entries (module path + one line each) — and carries detailed information only when the change is GLOBAL (build system, CI pipeline, cross-module behavior, new modules).
- Current-state docs (README / ARCHITECTURE / COMPLIANCE) describe the CURRENT state only — no dates, no "as of", no branch references, no "moved from X", no run-by-run narrative. History lives in git history and in the REQUIREMENTS.md documents.

## Standard Module Structure

```
module/
  README.md                 — Overview, features, quick-start, dependency badges (Tests shield = home of the test count)
  AGENTS.md                 — Module-specific conventions (references root AGENTS.md)
  CLAUDE.md                 — Symlink: CLAUDE.md -> AGENTS.md
  pom.xml                   — Maven POM
  build.gradle.kts          — Gradle build
  doc/
    ARCHITECTURE.md         — Module purpose, Mermaid diagrams, design decisions
    COMPLIANCE.md           — Spec compliance matrix (where the module implements a spec)
    REQUIREMENTS.md         — Historical requirements tracking (append-only)
  src/main/java/
  src/test/java/
```

Every leaf module MUST have all files. New modules without these are **non-compliant** — the complete rule set (tiers, ownership, formatting, new-module checklist, verification discipline) is [doc/DOCUMENTATION_PRINCIPLES.md](doc/DOCUMENTATION_PRINCIPLES.md).

### Documentation Scoping (what each doc may hold)

- **AGENTS.md / CLAUDE.md** — strategic + important tactical only: module purpose, key interfaces, package breakdown, module-specific conventions/invariants, test *patterns*, 1–2 line tactical implications of recent fixes (with a pointer to ARCHITECTURE.md). **Never**: test counts (total or per-suite), CI run IDs / per-run narratives, dates, "as of", branch references, iteration stories.
- **README.md** — current overall info that MAY depend on commit: overview, features, quick-start, badges. The `Tests` shield is the home of the test count — update it when the count changes.
- **doc/ARCHITECTURE.md** — design decisions + distilled rationale (mechanism + invariant). No run-by-run narrative, no dates.
- **doc/REQUIREMENTS.md** — append-only history: per-commit entries, CI run numbers, iteration sequences, the "why it took N iterations" record.

### Documentation Format Rules
- **README.md**: Must include shields (Java, Maven, License, Tests, Version). Mermaid or text diagrams only — no ASCII art.
- **doc/ARCHITECTURE.md**: Mermaid diagrams (graph TD, LR, sequenceDiagram) — no ASCII art
- **doc/COMPLIANCE.md**: spec sections → status → test ref
- **doc/REQUIREMENTS.md**: Commit-based entries (append-only, historical)
- **AGENTS.md**: References root AGENTS.md with a relative link; carries no volatile per-commit info (see Documentation Scoping)

## Build System Consistency

**CRITICAL**: Two independent build systems (Maven and Gradle) with different module resolution strategies.

### Key Differences
1. **Maven root POM declares all top-level modules** (aggregators `sql`, `mdb-stat`, `mdb-distributed` declare their nested children in their own POMs); inter-module deps' versions are centralized in the root `dependencyManagement` block (child POMs declare `ssg` deps version-less). Adding a new inter-module dependency requires a matching `dependencyManagement` entry — a version-less dep with no entry makes the entire reactor fail to load.
2. **Gradle uses settings.gradle.kts** — fully declares all projects (nested sub-modules get explicit `project(":name").projectDir = file(dir)` mappings); inter-module deps are `project(...)` references.
3. **Dependency groupId is `ssg`** — never `ssg.mdb`.
4. Every module present in one reactor MUST be present in the other (the `mdb-demos` demo module included).
5. Aggregator projects (`mdb-distributed`, `mdb-sql` → `sql/` dir, `mdb-stat`) have no Java sources — Gradle skips the `java-library` plugin for them, Maven publishes them as POM packaging.

### Pre-Approved Build Commands
```bash
mvn install -DskipTests
./gradlew test
```

### Verification Checklist
- [ ] `mvn compile -DskipTests` succeeds
- [ ] `./gradlew test` succeeds
- [ ] No module references a non-`ssg` groupId for inter-module deps
- [ ] All modules with tests declare JUnit + AssertJ test dependencies
- [ ] Both reactors list the same module set

---

## Coverage Policy

- JaCoCo attaches ONLY with `-PenableCoverage=true` (Gradle) — normal builds pay zero instrumentation cost.
- The Coverage Gate is a REAL gate: per-module LINE floor (80 % default, ratcheted baseline floors in root `build.gradle.kts` `coverageFloors`), aggregate floor in the same file. `native/` (C++), `mdb-demos`, and integration/benchmark-tagged tests are OUT of the Java floor (D-2). Missing exec data hard-fails the gate.
- Tag-gated-only modules (`mdb-ipc`, `mdb-jni`, `mdb-distributed/server`) and contract-only modules (the `*-api` leaves with no in-module tests) are skipped in the normal run and logged — a floor there would depend on a gated run.
- Floors are ratchets calibrated to the measurement with a variance margin. Raise a module's floor in `build.gradle.kts` `coverageFloors` once its coverage climbs. A zero-headroom floor plus CI timing variance flips the gate — the fix is pin tests (see Testing), never lowering the floor.
- The ledger lives in `doc/plans/coverage/WIP_COVERAGE.md`; per-module coverage policy entries go to each module's `doc/REQUIREMENTS.md`.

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
4. **Gated tests** (integration tag, `@EnabledIfSystemProperty`, benchmark) never run in CI without explicit opt-in — see Running Integration Tests for the per-reactor commands.

### Final Verification Protocol (MUST run before reporting "verified")

**Before any PR, run BOTH build systems:**

1. **Maven:** `mvn clean test`
2. **Gradle:** `./gradlew clean test`

(`clean` gives the fresh state; Test tasks never restore from the build
cache, so the suite runs live without `--rerun-tasks`.)

**NEVER report "verified" without explicitly running BOTH Maven and Gradle clean test commands.**

### CI Behavior

- **Build once, test per platform**: the `build` job (ubuntu) is the ONLY
  Maven Central client for the run — ONE dependency download + ONE full
  compile per pipeline run, priming the shared OS-agnostic warm cache
  (`modules-2`, `build-cache-1`, wrapper). It also resolves the two
  configurations `classes`/`testClasses` do not touch: the JaCoCo agent
  jar (`primeJacocoAgent` — registered only with `-PenableCoverage=true`)
  and every module's test runtime classpath (`resolveTestRuntime`). The
  per-platform test jobs are TEST ONLY — compile outputs restore
  FROM-CACHE from the build job, and Test tasks never enter the build
  cache (`outputs.cacheIf { false }` in `build.gradle.kts`), so every job
  runs the suite live (no `clean`/`--rerun-tasks`)
- **ubuntu is the always-on platform**; `run-macos` label on a PR enables the macOS test run (disabled by default)
- `run-windows` label on a PR enables the Windows test run (disabled by default)
- The coverage gate is a REAL gate (per-module LINE floors + aggregate floor, root `build.gradle.kts` `jacocoCoverageGate`) and is **disabled by default on PRs** — it runs automatically on push to `master`/`productize`, or on PR with the `run-coverage` label
- Checkout line endings are pinned LF by `.gitattributes` — a CRLF checkout
  changes the warm-cache key (hashFiles) AND every build-cache input hash,
  defeating the whole warm cache on Windows
- Node.js 24 forced via `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: true`

---

## Documentation & Graphics Guidelines

### Mermaid Graphics (REQUIRED)
Always use Mermaid diagrams instead of ASCII graphics. Use Mermaid `graph TD` or `graph LR` for architecture diagrams. Use Mermaid sequence diagrams for protocol flows.

### Documentation Update Checklist
Before committing changes that affect code structure:
1. Update README.md: module descriptions, build instructions
2. Update module docs — if the module's public API changed
3. Update AGENTS.md: add any new structural rules or build system changes
