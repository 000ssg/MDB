# mdb-cache — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Write-behind queue, read LRU cache, and pack-file support decorating any
`FragmentStore`.

## Module Invariants

- `CacheConfigConflictException` prevents stacking two write-behind caches
  (flush semantics would break); stacking two read caches is allowed.
- `flushSnapshot(snapshot)` is called by the TX manager before commit; it
  flushes only the given snapshot's queued writes.
- C++ parity: `native/src/fragment_cache.cpp` implements identical semantics
  and the same binary pack-file format — both sides read each other's `.pack`
  files.
- The `JFR` events in `ssg.mdb.cache.events` must be extended when cache
  behaviour changes (see existing event classes for the pattern).
