# MDB Compliance — Index

Per-module compliance detail lives in the module that owns the spec surface;
this file is the index.

| Spec surface | Compliance home | What it covers |
|--------------|-----------------|----------------|
| Server wire protocol (commands 0-16) + structured/partial fragments | [mdb-server-java/doc/COMPLIANCE.md](mdb-server-java/doc/COMPLIANCE.md) | Feature matrix across the 7 server variants (4 Java, 3 C++), proven by `ServerComplianceTest` |
| Shared memory segment layout | [mdb-shmem/doc/COMPLIANCE.md](mdb-shmem/doc/COMPLIANCE.md) | Byte layout ↔ `native/include/shmem_layout.h` mirror, guarded by `ShmemLayoutTest` |
| Distributed protocol (commands 20-29) | [mdb-distributed/doc/COMPLIANCE.md](mdb-distributed/doc/COMPLIANCE.md) | Command coverage in Java master/remote and C++ master, proven by the distributed test suites |

## Test Run Policy

- Normal `mvn test` / `./gradlew test` runs the non-integration compliance
  tests (Java variants, in-process).
- C++ variants require a native build plus `-Dmdb.integration=true` and
  `-Dmdb.server.path=...` — they are tag-gated and excluded from the normal CI
  run (see root `AGENTS.md` → Running Integration Tests).
