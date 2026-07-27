# mdb-cache — Development Guide

## Key Classes

| Class | Package | Notes |
|-------|---------|-------|
| `CachingFragmentStore` | `ssg.mdb.cache` | Entry point; stacks write and read cache on any delegate |
| `CacheConfig` | `ssg.mdb.cache` | Immutable Java record; use `withX()` fluent builders |
| `FragmentWriteCache` | `ssg.mdb.cache` | Internal; do not use directly |
| `FragmentReadCache` | `ssg.mdb.cache` | Internal; do not use directly |
| `PackFileWriter` | `ssg.mdb.cache` | Static utility: `write(path, fragments)` |
| `PackFileReader` | `ssg.mdb.cache` | Instance: `loadAll()` or `load(FragmentId)` |
| `PackFormat` | `ssg.mdb.cache` | Constants only; byte offsets for the pack file binary format |

## flushSnapshot

`CachingFragmentStore.flushSnapshot(snapshot)` is called by the Java TX manager before committing
a transaction. It extracts all queued writes for the given snapshot, flushes them (as individual
`.frag` or as a `.pack`), and leaves other snapshots' writes in the queue.

The equivalent call in C++ is `CachingFragmentStore::flushSnapshot(snapshot)` in `fragment_cache.cpp`.

## C++ Parity

The C++ `native/src/fragment_cache.cpp` implements the same write-behind + read-LRU + pack-file
semantics. Key differences are cosmetic (C++ uses `std::deque`, `std::list`, and `std::unordered_map`
instead of Java collections). The binary pack file format is identical; both can read each other's files.

## Adding a New Cache Event

JFR events live in `ssg.mdb.cache.events`. To add a new event:

1. Create a class extending `jdk.jfr.Event` with `@Label` and `@Description` annotations.
2. Instantiate and `commit()` it at the appropriate point in `CachingFragmentStore`.
3. Add a test to `CachingFragmentStoreTest` verifying the event fires under the right conditions.
