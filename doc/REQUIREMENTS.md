# MDB Requirements

## Project Timeline

| Item | Value |
|------|-------|
| Start date | 2026-06-16 |
| Java version | 25 |
| Build systems | Maven + Gradle (dual) |
| C++ standard | C++20 |
| Java modules | 16 |
| Java tests | 69 |
| C++ tests | 58 |

## Table of Contents
- [Initial Implementation](#commit-initial---initial-implementation-2026-06-16)
- [Integration Tests & Comparison](#commit-integration---integration-tests--comparison-2026-06-16)

---

## Commit: `initial` — Initial Implementation (2026-06-16)

### Original Request
> create java maven/gradle project in /Users/sergey.sidorov/NetBeansProjects/MDB for java + C++ DBMS. java maintains fragmented per-column database logical structure and writes/reads it via shared memory issuing fragments load/save commands via the same memory. C++ code part handles load/save operations and locks fragments im memory while performing it. fragments in memory may have different size though refer to same logical amount of data (1 fragment refers to portion of column data for rows associated with that fragment). C++ code stores fragments using DB naming conventions (should be shared via same memory) for DB snapshot, namespace, table, column, fragment. data are compressed on save and uncompressed on load so in memory only uncompressed data appear. allow also opposite approach: memory always contains compressed data for fragment and java code is responsible for its compression/uncompression leaving to C++ only files load/unload. original implementation must ensure proper synchronized data handling by both components without excessive logic on fragments content - just ensure database structure can be maintained on java level (snapshots, namespaces, tables, columns, fragments) and mutliple load/save operations in java and C++ compression modes pass data correctly. for tests use DB with 3 namespaces (home, work, leisure) with 5 tables in each and from 5 to 50 columns per table. demonstrate DB creation, making snapshot, DB scanning, db deletion. use 65535 rows per fragment but allow it to be configured. ensure with tests each component correctly manipulates with data. allow 2-way interaction of java with C++: JNI and 2 applications using shared memory. provide detailed documentation on data flow for each case with comparison of approaches. write documentation in a way similar to /Users/sergey.sidorov/NetBeansProjects/lego-flow project. split java part into reasonable modules.

### Reformulated Requirements

1. Java manages logical database structure: namespaces, tables, columns, fragments, snapshots.
2. Fragment addressing: `(snapshot, namespace, table, column, fragmentId)`, stored as `<base>/<snap>/<ns>/<table>/<col>/<id>.frag`.
3. Default rows per fragment: 65535; must be configurable.
4. C++ handles fragment file I/O; Java communicates via shared memory.
5. Two compression modes: SERVER_SIDE (C++ compresses/decompresses) and CLIENT_SIDE (Java compresses/decompresses).
6. Two integration modes: JNI (in-process) and shared memory IPC (two-process).
7. Shared memory protocol uses fixed-size command slots with polling synchronization.
8. Java compression codecs: LZ4, Snappy, ZSTD.
9. C++ compression libraries: LZ4, ZSTD (with identity fallback).
10. Test database: 3 namespaces × 5 tables × 5–50 columns; demonstrate creation, snapshot, scan, deletion.
11. Both JNI and IPC integration test suites run against the same test schema.
12. Documentation follows lego-flow style: badges, Mermaid diagrams, per-module README/CLAUDE/ARCHITECTURE, root DATA_FLOW.md.

### Final Design Decisions

- **6 Java modules**: mdb-api (interfaces), mdb-core (logic), mdb-shmem (protocol), mdb-compression (codecs), mdb-jni (JNI), mdb-ipc (IPC).
- **Dual build**: Maven + Gradle in parallel, mirroring lego-flow.
- **Shared memory layout**: 256-byte header + N×512-byte command slots + data arena. Layout constants duplicated in Java (`ShmemLayout.java`) and C++ (`shmem_layout.h`) — must remain identical.
- **Polling synchronization**: Java spins on slot status with 1ms sleep; C++ server loops over all slots. Simple and avoids POSIX semaphore complexity for the reference implementation.
- **Fragment registry**: in-memory only; no schema persistence across JVM restarts.
- **Snapshot model**: copies fragment registry entries (metadata), not data files — snapshot refers to already-existing files.
- **Compression wire format**: 4-byte LE original-size prefix + compressed payload — same format in both Java and C++ implementations to allow cross-side interoperability.
- **Integration tests guarded** by `@EnabledIfSystemProperty(named="mdb.integration", matches="true")` — no native build required for CI.

### Implementation Details

**mdb-api**: `FragmentId`, `Fragment`, `MdbConfig`, `FragmentStore`, `CompressionCodec`, `DatabaseStructure`, `CompressionMode`, `IntegrationMode`, `CompressionAlgorithm`, `MdbException`, `MdbStorageException`, `MdbCompressionException`.

**mdb-core**: `FragmentRegistry`, `NamespaceRegistry`, `SnapshotRegistry`, `ColumnDataManager`, `DatabaseImpl`, `DbScanner`, `DbScanResult`.

**mdb-shmem**: `ShmemLayout`, `CommandSlot`, `CommandType`, `SlotStatus`.

**mdb-compression**: `Lz4CompressionCodec`, `SnappyCompressionCodec`, `ZstdCompressionCodec`, `CompressionCodecFactory`.

**mdb-jni**: `MdbNative`, `NativeLibraryLoader`, `JniFragmentStore`.

**mdb-ipc**: `ShmemChannel`, `ShmemFragmentStore`, `ShmemServerProcess`.

**native/**: `fragment_store.h/cpp`, `compressor.h/cpp`, `shmem_layout.h`, `shmem_server.h/cpp`, `main_server.cpp`, `jni_bridge.cpp`, `ssg_mdb_jni_MdbNative.h`, CMakeLists.txt, GoogleTest suites.

### Test Coverage

- `mdb-api`: 6 tests — FragmentId path, MdbConfig builders/validation
- `mdb-core`: 8 tests — FragmentRegistry, DatabaseImpl CRUD/snapshot/scan/drop
- `mdb-shmem`: 3 tests — slot offsets, CommandSlot round-trip, string truncation
- `mdb-compression`: 6 parameterised tests (LZ4/Snappy/ZSTD) — round-trip + compression ratio
- `mdb-jni` (integration): 6 tests guarded by `mdb.integration=true` — creation, snapshot, scan, deletion, both compression modes
- `mdb-ipc` (integration): 5 tests guarded by `mdb.integration=true` — same scenarios via IPC
- C++ (GoogleTest): 10 tests — FragmentStore (6) + Compressor (4)
- **Total pure-Java tests**: 24 passing
- **Total C++ tests**: 10 passing

---

## Commit: `integration` — Integration Tests & Comparison (2026-06-16)

### Original Request
> add integration tests for both modes and execute them. create document with comparison of the two variants and recommendations. Note: actual single and 2-process runs must be executed and, if any specifics of running detected - documented. also add costs document and apply same rules for documentation as in referred project.

### Reformulated Requirements

1. Execute JNI integration tests (`mdb-jni`) with actual native library.
2. Execute IPC integration tests (`mdb-ipc`) with actual C++ server binary.
3. Record per-test timing data from test runs.
4. Document any platform-specific issues discovered during execution.
5. Create `doc/INTEGRATION_COMPARISON.md` with measured timings, architectural comparison, compression mode comparison, runtime specifics, and recommendations.
6. Create `doc/COSTS.md` following lego-flow format (metrics table per session).
7. Update `doc/REQUIREMENTS.md` with this section.
8. Update `CLAUDE.md` and `mdb-ipc/doc/ARCHITECTURE.md` with macOS file-backed mmap findings.

### Integration Test Execution Results

Both suites were run via `mvn test -Dmdb.integration=true` on macOS Darwin 25.5.0 (arm64).

```
# JNI (requires: -Dmdb.native.path=.../libmdb_jni.dylib)
mvn test -pl mdb-jni -Dmdb.integration=true \
    -Dmdb.native.path=$(pwd)/native/build/libmdb_jni.dylib
Tests run: 6, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 8.158 s

# IPC (requires: -Dmdb.server.path=.../mdb-server)
mvn test -pl mdb-ipc -Dmdb.integration=true \
    -Dmdb.server.path=$(pwd)/native/build/mdb-server
Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 11.41 s
```

### Platform-Specific Findings (macOS)

#### macOS: POSIX shm_open objects are not filesystem-visible

On macOS, `shm_open(2)` creates kernel-managed `PSXSHM` objects. These do **not** appear as files
under `/private/tmp` or anywhere else in the filesystem, even when the object name starts with `/`.
They cannot be opened via `java.io.RandomAccessFile` or `java.nio.channels.FileChannel.open()`.

This was discovered via `lsof` output showing the segment as type `PSXSHM` with no filesystem path,
while `ls /private/tmp/mdb_test_shmem_manual` returned "No such file or directory" — despite the
C++ server running with the segment open.

**Resolution**: Replaced `shm_open` + `shm_unlink` with `open(2)` on a regular file path in
`/tmp`, followed by `ftruncate` and `mmap(MAP_SHARED)`. Both Java (`ShmemChannel.java`) and C++
(`shmem_server.cpp`) now use the same file path. The approach is portable: works on both macOS and
Linux. `MdbConfig.shmemName()` now holds a full file path (e.g. `/tmp/mdb_shmem`).

Key code changes:
- `native/src/shmem_server.cpp`: `::open()` instead of `shm_open()`; `::unlink()` on shutdown
- `mdb-ipc/src/main/java/ssg/mdb/ipc/ShmemChannel.java`: uses `RandomAccessFile` on the full path
- `mdb-ipc/src/main/java/ssg/mdb/ipc/ShmemServerProcess.java`: polls for file existence instead
  of sleeping a fixed duration

#### IPC server startup race condition

The original `ShmemServerProcess.start()` slept 500 ms after launching the process. Under load,
the C++ server occasionally had not yet created the shmem file when Java tried to open it.

**Resolution**: `start()` now polls `Files.exists(Path.of(shmPath))` with 50 ms intervals up to
3 seconds. If the process exits before the file appears, it captures and includes stdout/stderr in
the exception message.

#### Java 21 restricted method warning for native library loading

Loading a native library via `System.loadLibrary` or `System.load` on Java 21 emits:
```
WARNING: A restricted method in java.lang.System has been called
```
This is not a runtime error. Suppress with JVM arg `--enable-native-access=ALL-UNNAMED`.

### Key Measured Timings

| Test | JNI | IPC | Delta |
|------|-----|-----|-------|
| Single fragment round-trip (SERVER_SIDE compression) | 0.009 s | 0.126 s | 14× |
| DB creation (3 ns × 5 tables × 5–50 cols) | 2.017 s | 2.617 s | +30% |
| Snapshot creation | 2.059 s | 2.667 s | +29% |
| DB scan | 2.007 s | 2.685 s | +34% |
| DB deletion | 2.010 s | 3.301 s | +64% |

### Design Decisions (this commit)

- **File-backed mmap chosen over POSIX shm_open** for portability on macOS; no protocol or layout
  changes required — same `ShmemLayout` constants, same slot structure.
- **shmemName field reinterpreted** as a full file path in `MdbConfig`; callers must supply a
  directory prefix (e.g. `/tmp/`) explicitly. Tests use pid-suffixed path to allow parallel runs.
- **COSTS.md** follows lego-flow format: metrics table with token/tool/time/file/line estimates.
- **INTEGRATION_COMPARISON.md** documents measured timings, all 4 compression×integration combos,
  platform specifics, and a concise recommendation (JNI by default; IPC for fault isolation).

---

## Commit: `transactions` — Transaction Manager (2026-06-17)

### Original Request

> Create a new Maven module `mdb-tx` implementing optimistic-concurrency transaction management
> over any `FragmentStore`. Snapshot-isolated reads/writes, conflict detection (version-based +
> content hook), nested transactions, 20 unit tests, JNI benchmark, architecture docs.

### Requirements

1. Each transaction gets its own `_tx_<uuid>` snapshot directory for staged writes.
2. Reads check tx snapshot first, fall back to base snapshot (empty string = live).
3. Commit copies tx fragments to target snapshot, checks for conflicts, then cleans up.
4. Rollback deletes all tx snapshot fragments without merging.
5. Conflict = same fragment committed by another tx between this tx's begin and commit (version counter).
6. Nested transactions: inner tx base = outer tx's snapshot; commit merges inner into outer.
7. If no TransactionManager is used, TransactionalFragmentStore delegates directly.
8. ConflictDetector interface — extension point; default impl always returns false.

### Design Decisions

- **Optimistic concurrency** chosen over pessimistic locking to avoid blocking reads.
- **Version counter** (AtomicLong) incremented per commit; fragment versions tracked in ConcurrentHashMap.
- **Nested conflict detection** compares logical fragment identity across snapshots (reSnapshot helper).
- **TransactionalFragmentStore** is per-instance, not ThreadLocal — simpler API, caller responsible for thread safety.
- **DefaultConflictDetector** is a singleton constant; no allocation on the hot path.

---

## Commit: `temp-namespace-and-cpp-master` — Temporary Namespace + C++ Distributed Master (2026-06-18)

### Original Request

> Implement two features:
> 1. C++ distributed master — C++ SocketServer can act as master for Java remote nodes via coordPort = tcpPort + 1.
> 2. Temporary namespace — reserved namespace `_temp` whose fragments are never merged into `_live` on commit, never pushed to master, and auto-cleaned at transaction end.

### Requirements

1. `TemporaryNamespace.NAME = "_temp"` constant in `mdb-api`.
2. Java `TransactionManagerImpl.commit()` skips `_temp` fragments (never copies to live/target snapshot).
3. Java `RemoteFragmentStore.commitDelta()` filters out `_temp/` directory before pushing delta.
4. Java `DeltaPushProtocol.readDelta()` skips `_temp` namespace frames on the master side (second line of defence).
5. C++ `TxManager.listTxFragments()` skips files under `_temp/`.
6. C++ `DistributedServer` listens on `coordPort`, handles CMD_NODE_READY/PUSH_DELTA/HEARTBEAT from Java remotes.
7. C++ `main_server.cpp` accepts `--coord-port` flag to start `DistributedServer`.
8. All new tests pass.

### Design Decisions

- **Two-layer defence** for temp namespace exclusion: remote filters before sending; master filters on receive. This prevents any accidental push even if remote filtering is bypassed.
- **DistributedServer uses its own FileFragmentStore** sharing the same `basePath` as the shmem/socket servers. TxManager's internal mutex serialises concurrent commits safely.
- **FilterTempNamespace copies only when needed**: if no `_temp` subdir exists, `RemoteFragmentStore` returns the original txDir (zero overhead for the common case).
- **C++ DistributedServer is decoupled** from SocketServer — it runs on a separate port with independent accept loop and detached client threads.

### New Files

| File | Description |
|------|-------------|
| `mdb-api/.../TemporaryNamespace.java` | Reserved namespace constant + predicate |
| `native/include/distributed_server.h` | C++ coordination server header |
| `native/src/distributed_server.cpp` | C++ coordination server implementation |
| `native/test/distributed_server_test.cpp` | C++ tests: handshake, empty delta, _temp skip, heartbeat |
| `native/test/tx_manager_temp_test.cpp` | C++ tests: _temp skipped on commit, cleaned on rollback |
| `mdb-tx/.../TemporaryNamespaceTest.java` | Java tx tests: _temp skipped on commit, cleaned on rollback |
| `mdb-distributed/.../TemporaryNamespaceDistributedTest.java` | Distributed test: _temp not present on master after commit |
| `mdb-distributed/.../CppMasterInteropTest.java` | Disabled integration test: Java remote ↔ C++ master |
| `doc/TEMPORARY_NAMESPACE.md` | _temp semantics documentation |
| `doc/DISTRIBUTED.md` | Distributed mode documentation |

### Test Coverage

- Java new tests: 3 (TemporaryNamespaceTest ×2, TemporaryNamespaceDistributedTest ×1)
- C++ new tests: 6 (DistributedServerTest ×4, TxManagerTempTest ×2)
- All 35 C++ tests passing; all Java distributed tests passing


---

## Commit: unify_0_2_0 — Phase 1 (structure & docs) (2026-12-31)

Bring the project to lego-flow master discipline (plan: doc/plans/unify_0_2_0-PLAN.md;
effort: doc/plans/unify_0_2_0-WIP.md).

### Changes
- **docs/ → doc/ merge**: `docs/FRAGMENT_FORMAT.md` and `docs/samples/` moved into
  `doc/`; `docs/CODE_OVERVIEW.md` merged into `doc/ARCHITECTURE.md` (project goals,
  key design decisions table, known issues 1-6 — stale test-count table dropped, its
  home is the README badges per D-3; the incomplete-BUILD_COST_REPORT finding recorded
  here: sessions 13-16 carry `~TBD` token counts — fill from session logs or mark
  "not available"); `docs/DISTRIBUTED.md` unified with the old `doc/DISTRIBUTED.md`
  (comprehensive protocol reference + cluster-startup usage + C++ master v1 limitations).
- **Root docs**: `doc/DOCUMENTATION_PRINCIPLES.md` (cloned, MDB appendix);
  `PROGRESS.md` (live status); root `AGENTS.md` extended (Requirements Documentation,
  Standard Module Structure, Documentation Scoping, Build System Consistency);
  root `doc/COMPLIANCE.md` is now an index — the server-variant matrix moved to
  `mdb-server-java/doc/COMPLIANCE.md` (drop its run-narrative placeholders and change
  history, which belong in this file: the matrix has been proven since the
  ServerComplianceTest commit, C++ variants gated behind `mdb.integration`).
- **Module tier** (13 top-level + 8 nested): `AGENTS.md` + `CLAUDE.md` symlink in
  every module (native keeps its pair); `doc/REQUIREMENTS.md` seeded where missing;
  README badge block (Java/Version/Tests/MIT) in all 18 leaf READMEs with seed
  counts (Phase 4 refreshes from a fresh run); `sql/README.md` and
  `mdb-demos/README.md` created; `mdb-demos/doc/ARCHITECTURE.md` created.
- **CODE_OVERVIEW naming split resolved** (D-4): `mdb-cache` and `mdb-server-java`
  renamed `doc/CODE_OVERVIEW.md` → `doc/ARCHITECTURE.md`; the six modules having both
  (`mdb-api`, `mdb-core`, `mdb-tx`, `mdb-stat`, `mdb-distributed`, `sql`) merged the
  unique CODE_OVERVIEW sections into `doc/ARCHITECTURE.md` (type catalogs, commit
  steps, sub-module tables, data flows) and dropped the stale sections — the sql
  rowBits-default (16) and DECIMAL "scaled long" descriptions contradicted the code
  (verified: `RowIdEncoder` javadoc default 32; `ColumnValueEncoder` 3-segment
  encoding) and were superseded by ARCHITECTURE §2/§6; the sql row-ID-stale-after-
  vacuum ambiguity is recorded in root `doc/ARCHITECTURE.md` known issues (#7).
- **Compliance**: `mdb-shmem/doc/COMPLIANCE.md` (segment/slot layout ↔
  `native/include/shmem_layout.h`, guarded by `ShmemLayoutTest`),
  `mdb-server-java/doc/COMPLIANCE.md` (server-variant matrix home),
  `mdb-distributed/doc/COMPLIANCE.md` (commands 20-29 coverage incl. C++ master
  limitations).
- **Strays**: `settings.gradle.kotlin_error_check` removed (untracked build artifact),
  stale `modules_list.txt` removed; `sql/doc/MDB_EXTENSION.{md,plan}` →
  `sql/doc/plans/`.
- **Doc fix**: root `AGENTS.md` key-interfaces row `DecimalEncoder (sql/core)` was
  stale — no such class exists; the DECIMAL encoder is `ColumnValueEncoder` in
  `mdb-api` (row replaced).

### REFERENCES
- Per-module seeds: `mdb-api`, `mdb-core`, `mdb-shmem`, `mdb-compression`, `mdb-jni`,
  `mdb-ipc`, `mdb-tx`, `mdb-cache`, `mdb-server-java`, `mdb-demos` →
  `<module>/doc/REQUIREMENTS.md` (module doc tier entry).



---

## Commit: unify_0_2_0 — Phase 2 (build & deps) (2026-12-31)

### Changes
- `mdb-demos` added to the Maven reactor: new `mdb-demos/pom.xml` (parent `ssg:mdb`,
  version-less `ssg` inter-module deps, slf4j-api/slf4j-simple via new root
  `dependencyManagement` entries + `slf4j.version` property); root pom gains
  `<module>mdb-demos</module>`.
- Publish scope: Gradle root `build.gradle.kts` gains `nonPublishedProjects`
  (mdb-demos) — built and tested in the reactor, never deployed to GitHub
  Packages. The dead no-op `afterEvaluate` publish block in
  `mdb-demos/build.gradle.kts` was removed.
- Dependency pin alignment with the sibling unify_0_2_0 effort: assertj
  3.26.3 → 3.27.3 (`gradle.properties` + root pom `assertj.version` property).

### Verification
- Reactor consistency: 21 Gradle projects ↔ 21 Maven modules (13 top-level
  incl. mdb-demos + 8 nested) + root; `mvn -q validate` and
  `./gradlew projects` list the same set.
- `mvn clean compile -DskipTests` — BUILD SUCCESS (22 projects incl. demos).
- `./gradlew compileTestJava` — BUILD SUCCESS (assertj 3.27.3 resolves for all
  test sources).

### REFERENCES
- `mdb-demos/doc/REQUIREMENTS.md` — module entry for the Maven-reactor addition.

---

## Commit: unify_0_2_0 — Phase 3 (coverage policy) (2026-12-31)

### Changes (global — build system + cross-module policy)
- **JaCoCo wiring** (root `build.gradle.kts`): the `jacoco` plugin attaches to
  every non-aggregate subproject ONLY with `-PenableCoverage=true` — normal
  builds pay zero instrumentation cost (JaCoCo 0.8.14, JDK 25). Instrumentation
  includes `ssg.mdb.*`, excludes `ssg.mdb.demo.*`.
- **Coverage gate**: new `jacocoCoverageGate` task — per-module LINE floor
  (80 % default; below-80 % modules ratcheted to the next lower 5 % step in
  `coverageFloors`), aggregate floor 0.50 over the 11 in-scope modules.
  Parses the last LINE counter of each module's `jacocoTestReport.xml`;
  missing exec data with test results hard-fails. Skipped-with-log-line:
  tag-gated-only modules (`mdb-ipc`, `mdb-jni`, `mdb-distributed/server` —
  every test is `@Tag`/`@EnabledIfSystemProperty`-gated, none runs in the
  normal run), contract-only modules (the three `*-api` leaves with no
  in-module tests), and `mdb-demos` (out of scope, D-2). `native/` (C++
  GoogleTest, CMake) is outside the Java reactors entirely.
- **Pin tests** (timing-flipping branches from the Phase 3 audit):
  - `mdb-cache` — `FragmentReadCache` TTL expiry: package-private clock seam
    (`setClockForTesting`/`restoreClockForTesting`, `LongSupplier`) + two pin
    tests exercising both arms 1 ms on each side of the deadline
    (`ReadCacheTest.ttlNotExpiredAtDeadlineMinusOneMs` /
    `ttlExpiredAtDeadlinePlusOneMs`).
  - `mdb-server-java` — `VacuumTest.concurrentVacuumAndWrite_vacuumCompletesFirst`:
    hold budget 100 → 1000 ms so the wait budget outlasts the CI load regime
    (the `elapsed >= 50` assert had a 50 % flip window).
  - Audited and compliant as-is (no pin needed): `ServerComplianceTest`
    (5 s deadline polling + hard assert), `WriteQueueTest.timeoutFlush`
    (4× budget + close-time flush), benchmark suites (gated, D-2).
- **Docs**: root `AGENTS.md` gains the Coverage Policy section; coverage
  ledger at `doc/plans/coverage/WIP_COVERAGE.md` (baseline table, skip policy,
  floor history, pin-test register).

### Verification
- `./gradlew clean test -PenableCoverage=true jacocoTestReport jacocoCoverageGate`
  — all tests green; per-module: mdb-api 50.00, mdb-cache 94.06,
  mdb-compression 77.36, mdb-core 29.01, mdb-distributed/core 22.51,
  mdb-server-java 56.78, mdb-shmem 70.18, mdb-stat/core 47.11, mdb-tx 43.12,
  sql/core 55.13, sql/server 8.11 (all ≥ floor); AGGREGATE 52.7 % ≥ 50 % floor;
  `coverage-gate: PASS`.

### REFERENCES
- Per-module coverage policy entries: `mdb-api`, `mdb-cache`,
  `mdb-compression`, `mdb-core`, `mdb-server-java`, `mdb-shmem`, `mdb-tx`,
  `mdb-ipc`, `mdb-jni`, `mdb-demos` → `<module>/doc/REQUIREMENTS.md`;
  `sql` → `sql/doc/REQUIREMENTS.md` (sql/core, sql/server, sql/api);
  `mdb-stat` → `mdb-stat/doc/REQUIREMENTS.md` (stat/core, stat/api);
  `mdb-distributed` → `mdb-distributed/doc/REQUIREMENTS.md`
  (dist/core, dist/server, dist/api).

---

## Commit: unify_0_2_0 — Phase 4 (testing) (2026-12-31)

### Changes (global — dual-reactor run policy + test infrastructure)
- **Dual-reactor run consistency**: a plain `mvn test` ran the 32
  `@Tag("integration")` cluster tests while Gradle excluded them — the normal
  runs were different test sets. Maven surefire now excludes `integration` by
  default (root `surefire.excludedGroups` property; the redundant exclusion in
  the `jacoco-coverage` profile removed); Gradle's `excludeTags("integration")`
  became conditional. Gated opt-ins in both reactors: `mvn test -Pintegration`
  / `./gradlew test -PincludeIntegration=true`.
- **Gradle property forwarding**: the test task forwards `mdb.integration`,
  `mdb.benchmark`, `mdb.native.path`, `mdb.server.path` from Gradle properties
  into the test JVM (mirror of Maven's `-Dmdb.*` flags) — previously the
  property-gated suites had NO Gradle opt-in at all.
- **Test JVM**: default heap 2g (overridable `-PmdbTestHeap`) + OOM heap dump
  to `build/` — the Gradle default 512m OOMed the gated `CrmBenchmarkTest`,
  which also peaks above 1g.
- **Run policy documented** for every gate, both reactors: root `AGENTS.md`
  (3-tier gate table), `doc/COMPLIANCE.md` Test Run Policy,
  `mdb-distributed/README.md` (gated cluster run), `mdb-ipc` / `mdb-jni`
  READMEs (native-required gated runs).
- **Badges refreshed** to the fresh normal-run counts: root 69 → 417;
  mdb-api 42 → 49, mdb-cache 32 → 34, mdb-server-java 78 → 150,
  sql/server 3 → 6, mdb-distributed/server 32 → 0 (tag-gated; its gated
  suite is documented in the README Test Run Policy).

### Latch audit (all `Thread.sleep` sites, 12 distinct)
- `mdb-cache` `WriteQueueTest.timeoutFlush` — fixed sleep + single assert
  → poll of the volatile counter to a 5 s deadline (the flush runs on the
  scheduled-executor thread; a single assert could outrun the timer under
  load).
- `mdb-cache` `WriteQueueTest.enqueueAndFlushBySize` — misleading sleep
  removed (the size-triggered flush is synchronous).
- Compliant as-is (no change): `ReadCacheTest.ttlEviction` (sleep is a LOWER
  bound > TTL; the branch is pinned in Phase 3), `VacuumTest` holds (one
  fixed in Phase 3, the other a lower-bound assert on a lower-bound sleep),
  the `ServerComplianceTest` / `JavaServerFunctionalTest` deadline polls, TCP
  connects after the synchronously-bound `start()`, and the gated benchmark
  sites.

### Gated benchmark findings (first-ever run, `-Pmdb.benchmark=true`)
- OOM at the Gradle default heap → 2g default (above).
- Latent bug surfaced: `FileFragmentStore.commitDelta` names the result
  `_delta_<uuid8>_of_<base>` — 19 chars added per chained level; the depth-20
  materialization benchmark hit the 255-byte filesystem name limit
  (`File name too long`). Recorded as root `doc/ARCHITECTURE.md` known issue
  8; the benchmark depth range capped at 10 (feasible maximum ~13).

### Verification
- `mvn clean test` — 417 run / 57 skipped / 0 failures.
- `./gradlew clean test --rerun-tasks` — 417 run / 57 skipped / 0 failures
  (identical test set).
- Gated cluster run — `mvn test -Pintegration -pl mdb-distributed/server`:
  32 run / 2 skip / 0 failures; `./gradlew :mdb-distributed-server:test
  -PincludeIntegration=true`: identical.
- Gated benchmark — `./gradlew :mdb-server-java:test
  -Pmdb.benchmark=true` (default 2g heap): 178 run / 16 skip / 0 failures
  (16 = C++-variant skips, native build absent).

### REFERENCES
- `mdb-cache/doc/REQUIREMENTS.md` — latch audit fixes.
- `mdb-server-java/doc/REQUIREMENTS.md` — benchmark heap + depth cap +
  known issue 8.
- `mdb-distributed/doc/REQUIREMENTS.md` — run policy (gated cluster run).
- `mdb-ipc/doc/REQUIREMENTS.md`, `mdb-jni/doc/REQUIREMENTS.md` — README
  run-policy entries.

---

## Commit: unify_0_2_0 — Phase 5 (CI) (2026-12-31)

### Changes (global — CI pipeline)
- **ci.yml re-shape** (mirrors PEX / lego-flow master):
  - `build` — ubuntu-24.04 is the always-on platform (the old matrix ran
    ubuntu + macOS on every push/PR).
  - `build-macos` — new, ON-DEMAND via the `run-macos` PR label.
  - `build-windows` — ON-DEMAND via the `run-windows` PR label (test command
    aligned to `clean test --parallel --rerun-tasks`).
  - `coverage-gate` — was a report-only job (`mvn verify -Pjacoco-coverage`
    generated an aggregate report, no floor check). Now the REAL gate:
    `./gradlew clean test -PenableCoverage=true jacocoTestReport
    jacocoCoverageGate` — per-module LINE floors (80 % default,
    `coverageFloors` baselines) + aggregate floor, missing exec hard-fails;
    runs automatically on push to `master`/`productize` or on PR with the
    `run-coverage` label (was: always on unless `skip-coverage` label).
  - `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: true` added.
- **publish-hotfix.yml** — default branch `release-v0.1.0-fix` →
  `release-v0.2.0-fix` (D-5: the project is 0.2.0-SNAPSHOT); version/tag
  examples aligned to the 0.2.x line.
- **Root AGENTS.md** — new "CI Behavior" section (label policy + the
  real-gate policy); structural rule 4 generalized to the 3-tier gate.

### Verification
- All three workflow files parse as valid YAML (jobs: ci.yml =
  build/build-macos/build-windows/coverage-gate; publish-hotfix.yml =
  publish; release.yml = release).

---

## Commit: unify_0_2_0 — Phase 6 (final verification + docs sync) (2026-12-31)

### Final verification (both build systems, fresh runs)
- `mvn clean test` — BUILD SUCCESS: 417 run / 57 skipped / 0 failures.
- `./gradlew clean test --rerun-tasks -PenableCoverage=true
  jacocoTestReport jacocoCoverageGate` — BUILD SUCCESS: 417 run / 57 skipped
  / 0 failures (identical test set to Maven); `coverage-gate: PASS`
  (11 in-scope modules all ≥ floor; AGGREGATE 52.7 % ≥ 50 % floor;
  tag-gated-only / contract-only / demo modules skipped with log lines).
- Structural doc check across all 19 leaf modules + 3 aggregators
  (README + Tests badge, AGENTS.md, CLAUDE.md symlink → AGENTS.md,
  pom.xml + build.gradle.kts, doc/ARCHITECTURE.md + doc/REQUIREMENTS.md;
  aggregators own the nested sub-modules' doc/ tier; COMPLIANCE homes in
  mdb-shmem / mdb-server-java / mdb-distributed + root index; no dates or
  "as of" in current-state docs) — ALL PASSED.

### Docs sync
- `native/doc/REQUIREMENTS.md` seeded — the one gap found by the structural
  check (the C++ leaf's doc tier is now complete; Phase 1 had added
  AGENTS/CLAUDE/ARCHITECTURE).
- `PROGRESS.md` closed out (CLOSURE section, verified key facts);
  `doc/plans/unify_0_2_0-WIP.md` frozen.

### Closure
Branch `unify_0_2_0` complete: 6 commits (Phase 1 → Phase 6). Do NOT push —
push is owner-authorized only.

## Commit: CI: build-once pipeline (warm-cache priming, test-only jobs, LF pin) (2026-12-31)

### Change
- GLOBAL: `.github/workflows/ci.yml` re-shaped to the lego-flow
  build-once pattern (D-33/D-34), hardened per project (Test tasks are
  never cached):
  - NEW `build` job (ubuntu-24.04, always on) — the ONLY Maven Central
    client for the run: ONE dependency download + ONE full compile,
    priming the shared OS-agnostic warm cache (`modules-2`,
    `build-cache-1`, `wrapper`; the key includes the root build files —
    `**/` alone does not match root-level `build.gradle.kts`). It then
    resolves the two configurations `classes`/`testClasses` do not
    touch: `primeJacocoAgent` (the JaCoCo agent jar — registered only
    with `-PenableCoverage=true`, the standard plugin's attach mode, so
    the compile invocation carries the flag) and `resolveTestRuntime`
    (every module's test-runtime classpath — testRuntimeOnly deps are
    not pulled by any compile task), the resolve phase serialized
    (`--max-workers=1`) — a parallel multi-module resolve burst is what
    trips the rate limit. 429 retry with exponential backoff (5 attempts
    at ~0/1.5/4.5/10.5/22.5 min inside the 40-min deadline; retry only
    on the rate-limit signature, incl. the version-range resolution
    transient that 429s without a 429 in the log; non-429 failures fail
    immediately — a real compile error is never retried).
  - `build`/`build-macos`/`build-windows` (the old Build & Test jobs,
    each compiling + downloading per platform) → `test`/`test-macos`/
    `test-windows`: TEST ONLY, `needs: [build]` — compile outputs restore
    FROM-CACHE, zero downloads. Test tasks are never stored in or
    restored from the build cache (`outputs.cacheIf { false }` in
    build.gradle.kts), so every job runs the suite live — `clean` and
    `--rerun-tasks` dropped from every command (windows:
    `.\gradlew.bat test --parallel --no-daemon`).
  - `coverage-gate`: `needs: [build]`; command is now
    `./gradlew test -PenableCoverage=true jacocoTestReport
    jacocoCoverageGate` (no `clean`/`--rerun-tasks` — the agent always
    runs, the exec files are always written).
  - Caching: the per-job `${{ runner.os }}-gradle-caches-…` cache
    (cache@v4, OS-specific key, `~/.gradle/caches`) and the setup-java
    `cache: gradle` are replaced by the ONE shared warm cache step
    (OS-agnostic key `mdb-gradle-warm-v1-…` with the restore-keys prefix
    fallback); action bumps cache@v4→v5, upload-artifact@v5→v6.
- `build.gradle.kts`: `outputs.cacheIf { false }` on every Test task —
  results are never stored in OR restored from the build cache, so every
  job (per-platform, coverage gate) runs the suite live. lego-flow
  leaves Test tasks cacheable, so a warm-cache run restores most test
  results FROM-CACHE instead of running them (its own 2026-12-04 CI
  note); this closes that gap by construction. Compile outputs still
  restore FROM-CACHE; local UP-TO-DATE (no-clean) behavior is unchanged.
  NEW priming tasks: `primeJacocoAgent` (per-module + root aggregate,
  inside the `if (enableCoverage)` block — the standard plugin's
  agent configuration only exists in attach mode) and `resolveTestRuntime`
  (per-module + root aggregate, aggregators `mdb-distributed`/
  `mdb-sql`/`mdb-stat` excluded via `aggregatorNames`).
- `gradle.properties`: `org.gradle.caching=true` — the local build cache
  was OFF, so compile outputs could not restore FROM-CACHE across jobs
  at all; the warm cache's build-cache-1 path was inert without it.
- NEW `.gitattributes`: `* text=auto eol=lf` (+ `*.bat eol=crlf`) — a
  CRLF checkout (a Windows git with core.autocrlf=true) changes the
  warm-cache key (hashFiles over the checkout bytes) AND every
  build-cache input hash, so the shared warm cache never restores on
  Windows and every task re-executes (lego-flow run 130410383915: 247/247
  tasks re-ran on the windows agent).
- Root AGENTS.md: CI Behavior (build-once / test-per-platform policy, LF
  pin) + Final Verification Protocol (`--rerun-tasks` no longer needed
  locally — `clean` gives the fresh state). doc/RELEASE_PROCEDURE.md
  pre-release checklist aligned to `./gradlew clean test`.

### Verification
- Every ci.yml command smoke-tested locally 2026-12-31:
  `classes testClasses primeJacocoAgent -PenableCoverage=true`
  (compiles all modules; every non-aggregator module resolves 1 agent
  artifact), `resolveTestRuntime --max-workers=1` (all non-aggregator
  modules resolve their test-runtime classpath), `clean test` =
  417 / 0 / 0 (fresh XMLs), `test -PenableCoverage=true jacocoTestReport
  jacocoCoverageGate` = PASS (11 in-scope modules all ≥ floor;
  AGGREGATE 52.7 % ≥ 50 % floor; contract-only `mdb-distributed-api` /
  `mdb-sql-api` / `mdb-stat-api` and tag-gated `mdb-distributed-server` /
  `mdb-ipc` / `mdb-jni` skipped with log lines), no-clean `test` twice =
  64/64 up-to-date on the second run (local dev speed preserved);
  `mvn clean test` = BUILD SUCCESS, 417 run / 57 skipped / 0 failures
  (skips = the same gated set — dual-reactor parity).
- ci.yml parses as valid YAML; jobs: build, test, test-macos,
  test-windows, coverage-gate.

## Commit: coverage climb — mdb-core 29.01 % → 98.7 % (2027-01-01)

### Changes
- The flagged "biggest gap — test work target" module climbed: 45 in-module
  tests in mdb-core (TypeValidator row validation, ColumnValueCodec rank
  prefixes + indexed search, JsonTableDescriptorStore JSON round-trip,
  ColumnDataManager fragment I/O, DbScanner, SnapshotRegistry, plus
  DatabaseImpl drop paths and FragmentRegistry.unregisterAll). Floor 25 % →
  90 % and aggregate floor 50 % → 55 % in root `build.gradle.kts`
  (aggregate 52.7 % → 58.6 %). Test count 417 → 462.
- Fixed a latent defect in the coverage gate found during the climb: the
  failure message used `String.format("%0f", ...)` in both failure branches —
  an invalid format that throws MissingFormatWidthException exactly when the
  gate must report a below-floor module, masking the real failure. Now `%.0f`.
- Verification: full gate PASS (mdb-core 98.7 / floor 90, AGGREGATE 58.6 % /
  floor 55 % over 11 in-scope modules); `mvn clean test` = 462 / 0 / 0;
  `./gradlew clean test` = 462 / 0 / 0 (dual-reactor parity).

### REFERENCES
- mdb-core/doc/REQUIREMENTS.md — the 45 tests, the floor ratchet, the
  unreachable-arm breakdown, the latent addRankPrefixesVariable finding
- doc/plans/coverage/WIP_COVERAGE.md — re-measurement section + floor
  history rows

## Commit: CI — cross-OS warm-cache restore for the Windows job (2027-01-01)

### Problem
Run 143474622633 (ref `15ddc96`, merge of `e71cd28` into `67dab1a`) was
fully green — the only anomaly: the Windows test job took 2m34s vs 37s
(ubuntu) / 40s (macos) for the same `gradlew test`, running 64/64 tasks
executed vs 32+32 from cache on the POSIX jobs.

### Root cause
`actions/cache` matches entries by a `version` that hashes the archive
tool (which differs per runner OS) + the cached paths; with the default
`enableCrossOsArchive: false`, an entry whose version differs from the
runner's is "identified as a unique cache" and never restored. The warm
cache is primed by the ubuntu `build` job, so every windows-latest run
missed it — the run logged `Cache not found for input keys:
mdb-gradle-warm-v1-09c70553…` at 21:44:35, 11 s after macos RESTORED
that exact entry and 21 s after the build job SAVED it (POSIX runners
share the archive tool, so they match each other). Windows then
re-downloaded all dependencies and recompiled all modules. No tests
were skipped: the same 14 `:test` tasks ran live on every platform
(Test tasks are never build-cached) — the suite simply ran cold.
Cross-confirmed in the PEX run 143392711372 (windows 98/98
re-executed, the identical miss).

### Fix
- `enableCrossOsArchive: true` on all five warm-cache steps (build +
  the four consuming jobs) — hosted runners carry the tools cross-OS
  archives need (Windows ships tar; zstd is preinstalled).
- Key prefix `mdb-gradle-warm-v1-` → `v2-`: the v1 pool is
  MIXED-FORMAT — that run's windows job SAVED a windows-native entry
  for the same key alongside the build job's POSIX one — and a failed
  restore hard-fails the action (there is no no-cache fallback), so
  the pool starts fresh under cross-OS semantics. One-time cost: the
  next run's cold build.
- ci.yml comments: the "slow Windows build" phrasing is dropped — with
  cross-OS restore the windows job compiles FROM-CACHE like the other
  platforms.

### Run 143474622633 otherwise verified as expected
- All 5 jobs green, zero errors; the same 14 `:test` tasks on all
  platforms; coverage gate PASS at the then-current floors (mdb-core
  29.0 % / 25 %, AGGREGATE 52.7 % / 50 %, 11 in-scope modules, 6
  skipped with logged reasons) — matching the local state at `e71cd28`
  (the pushed tip, i.e. `572b038^`). The mdb-core 98.7 % state
  (floors 90/55) lands with local `572b038` and is enforced on the
  next run after the push.
- PEX and RWAMP carry the same latent issue in their warm-cache steps
  (both showed the identical Windows miss); out of scope for this
  commit.
