# MDB Compliance — Index

Per-module compliance detail lives in the module that owns the spec surface;
this file is the index.

| Spec surface | Compliance home | What it covers |
|--------------|-----------------|----------------|
| Server wire protocol (commands 0-16) + structured/partial fragments | [mdb-server-java/doc/COMPLIANCE.md](mdb-server-java/doc/COMPLIANCE.md) | Feature matrix across the 7 server variants (4 Java, 3 C++), proven by `ServerComplianceTest` |
| Shared memory segment layout | [mdb-shmem/doc/COMPLIANCE.md](mdb-shmem/doc/COMPLIANCE.md) | Byte layout ↔ `native/include/shmem_layout.h` mirror, guarded by `ShmemLayoutTest` |
| Distributed protocol (commands 20-29) | [mdb-distributed/doc/COMPLIANCE.md](mdb-distributed/doc/COMPLIANCE.md) | Command coverage in Java master/remote and C++ master, proven by the distributed test suites |

## Test Run Policy

- Normal `mvn test` / `./gradlew test` runs the same test set in both
  reactors: the non-integration compliance tests (Java variants, in-process).
  Gated suites are excluded by tag/property in both builds:
  - `@Tag("integration")` (distributed cluster, mdb-distributed/server) —
    gated run: `mvn test -Pintegration` /
    `./gradlew test -PincludeIntegration=true`.
  - `@EnabledIfSystemProperty("mdb.integration")` — C++ variants require a
    native build plus `-Dmdb.integration=true` and `-Dmdb.native.path=...` /
    `-Dmdb.server.path=...` (see root `AGENTS.md` → Running Integration Tests).
  - `@Tag("benchmark")` + `mdb.benchmark` — gated run: `mvn test -Pbenchmark`
    / `-Dmdb.benchmark=true`.
