# mdb-server-java — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Pure Java drop-in for the C++ `mdb-server`: identical wire protocol over shmem,
TCP, and UDP; in-process `JavaMdbServerThread` for tests; `DirectMdbServer`
bypasses the wire layer.

## Module Invariants

- Returns **error code 99** for distributed commands 20-29 on data ports —
  they are handled only by the coordination servers (root AGENTS.md → Server
  Variants).
- `JavaShmemServer` uses `MappedByteBuffer` + per-slot `Object` locks.
  **Never reintroduce `Unsafe.compareAndSwapInt(null, addr)`** — it SIGSEGVs on
  OpenJDK 25 (see root AGENTS.md → Java Server Notes).
- The server-variant feature matrix lives in
  [doc/COMPLIANCE.md](doc/COMPLIANCE.md) — update it in the same commit as the
  test that proves or unproves a cell.
