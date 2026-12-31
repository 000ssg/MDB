# mdb-ipc — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Two-process shared memory IPC client: `ShmemFragmentStore`, `ShmemChannel`,
and `ShmemServerProcess` (C++ daemon lifecycle).

## Module Invariants

- Shared memory is a **file-backed mmap** (plain file, e.g. `/tmp/mdb_shmem`),
  never `shm_open` — `shm_open` objects are not filesystem-visible on macOS.
- `MdbConfig.shmemName()` must be a full file path.
- Tests use pid-suffixed shmem paths to allow parallel runs.
- Integration tests are tag-gated: run with
  `mvn test -pl mdb-ipc -Dmdb.integration=true -Dmdb.server.path=...`.
