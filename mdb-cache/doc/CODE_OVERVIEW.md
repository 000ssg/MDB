# mdb-cache — Code Overview

See also: [Top-level overview](../docs/CODE_OVERVIEW.md)

## Purpose

`mdb-cache` provides a pluggable caching layer for any `FragmentStore`. It combines:
- **Write-behind queue**: fragments are buffered and flushed asynchronously (or on explicit flush).
- **Pack-file batching**: when enough fragments accumulate, they are written as a single `.pack`
  file instead of individual `.frag` files, reducing IOPS.
- **Read LRU cache**: loaded fragments are kept in memory with TTL and size-capped eviction.

The C++ equivalent in `native/src/fragment_cache.cpp` implements identical semantics and the same
binary pack-file format, so both sides can read each other's pack files.

## Components

| Class | Role |
|-------|------|
| `CachingFragmentStore` | Entry point; composes `FragmentWriteCache` + `FragmentReadCache`; exposes `flush()`, `flushSnapshot(String)`, `readCacheStats()` |
| `CacheConfig` | Immutable record with all tuning knobs; `defaults()` factory + fluent `withX()` builders |
| `CacheConfigConflictException` | Thrown when a write-backed store wraps another write-backed store |
| `FragmentWriteCache` | Internal; holds the write queue; handles pack-file decision and flush |
| `FragmentReadCache` | Internal LRU with TTL and max-bytes eviction; tracks hits/misses in `CacheStats` |
| `PackFileWriter` | Static: writes multiple fragments into a single `.pack` file |
| `PackFileReader` | Instance: `loadAll()` or `load(FragmentId)` from a pack file |
| `PackFormat` | Byte-offset constants for the pack file binary format |
| `PackIndex` | In-memory map: fragment path → `(packFilePath, offset, length)`; rebuilt on pack-file load |
| `CacheStats` | Snapshot of entries, bytes, hits, misses |

## Configuration Knobs

| Config field | Default | Effect |
|-------------|---------|--------|
| `readCacheEnabled` | true | Enable/disable read LRU |
| `readCacheMaxEntries` | 10,000 | LRU capacity (entries) |
| `readCacheMaxBytes` | 512 MB | LRU capacity (bytes) |
| `readCacheTtlMs` | 60,000 | TTL for LRU entries |
| `flushQueueMaxFragments` | 1,000 | Flush write queue when this many fragments queued |
| `flushQueueTimeoutMs` | 5,000 | Flush write queue after this many ms idle |
| `packingEnabled` | true | Batch into pack files instead of individual fragments |
| `packMinFragments` | 8 | Minimum fragments needed to create a pack file |

`CacheConfig.disabled()` creates a pass-through config: write cache off, read cache off.

## flushSnapshot

`flushSnapshot(String snapshot)` is called by `TransactionManagerImpl` before committing a
transaction. It extracts from the write queue only fragments belonging to the given snapshot,
flushes them immediately (pack or individual), and leaves other snapshots' fragments in the queue.

## Tests

Tests are in `src/test/java/ssg/mdb/cache/`:
- `CachingFragmentStoreTest` — 11 tests: write queue, flush, read cache hit, pack files, delete invalidation, flushSnapshot, double-cache conflict
- `ReadCacheTest` — 8 tests: put/get, miss, TTL eviction, LRU eviction, byte-size eviction, invalidate, stats
- `WriteQueueTest` — 5 tests: queue, flush, timeout flush, max-fragment flush
- `PackFileTest` — 4 tests: write/read round-trip, multi-fragment, partial load
- `PackIndexTest` — 4 tests: register, lookup, invalidate, multi-pack
