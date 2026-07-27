# MDB Caching Layer — Configuration & Tuning Guide

Module: `mdb-cache` | Class: `CachingFragmentStore`

---

## 1. Overview

The caching layer wraps any `FragmentStore` and adds two complementary subsystems:

- **Write queue** — accumulates `save()` calls and flushes them in batches (write-behind). Reduces per-fragment disk I/O by coalescing writes. Pack files group multiple fragments into a single larger write when beneficial.
- **Read cache** — LRU cache with byte-size cap and TTL eviction. Eliminates repeated disk reads for recently accessed fragments.

Both subsystems are independently configurable and can be disabled for baseline comparisons.

---

## 2. Configuration Reference

All settings live in `CacheConfig` (a Java record). Use `CacheConfig.defaults()` as the starting point.

### Write Queue

| Field | Type | Default | Valid Range | Description |
|-------|------|---------|-------------|-------------|
| `writeCacheEnabled` | boolean | `true` | — | Enable the write queue. When false, `save()` goes directly to the delegate. |
| `flushQueueMaxFragments` | int | 64 | 1–10,000 | Trigger a flush when the queue reaches this count. Lower = more responsive; higher = better throughput. |
| `flushQueueTimeoutMs` | long | 500 | 10–600,000 | Flush even if the queue is small after this delay (ms). Guards against stale data. |
| `storeCompressedInWriteCache` | boolean | `false` | — | Keep compressed bytes in the queue (experimental). Keep false unless you understand the codec interaction. |

### Pack Files

| Field | Type | Default | Valid Range | Description |
|-------|------|---------|-------------|-------------|
| `packingEnabled` | boolean | `true` | — | Group flushed fragments into `.pack` files instead of writing individual `.frag` files. |
| `packMinFragments` | int | 4 | 1–1,000 | Only write a pack file when the flush batch has at least this many fragments. Smaller batches are written individually. |
| `packMaxSizeBytes` | long | 32 MB | 1 MB–4 GB | Split a group into multiple pack files if it would exceed this size. |

### Read Cache

| Field | Type | Default | Valid Range | Description |
|-------|------|---------|-------------|-------------|
| `readCacheEnabled` | boolean | `true` | — | Cache loaded fragments. When false, every `load()` goes to disk. |
| `readCacheMaxEntries` | int | 10,000 | 100–1,000,000 | Evict LRU entries when the count exceeds this. |
| `readCacheMaxBytes` | long | 128 MB | 1 MB–∞ | Evict LRU entries when total cached bytes exceed this. |
| `readCacheTtlMs` | long | 60,000 | 1,000–∞ | Expire entries older than this (ms). 0 effectively disables TTL. |

---

## 3. Write Queue Behaviour

### Flush Triggers

There are three triggers that cause the write queue to flush:

```mermaid
flowchart TD
    E[enqueue fragment] --> Q[add to queue]
    Q --> S{size >= flushQueueMaxFragments?}
    S -- yes --> F[flush now]
    S -- no --> T[wait]
    T --> TM{timeout fires?}
    TM -- yes --> F
    TM -- no --> T
    C[close / shutdown] --> F
    F --> D{packingEnabled AND size >= packMinFragments?}
    D -- yes --> P[write .pack file]
    D -- no --> I[write individual .frag files]
```

1. **SIZE trigger** — fires synchronously when `enqueue()` causes the queue to reach `flushQueueMaxFragments`. The enqueue call blocks until the flush completes.
2. **TIMEOUT trigger** — a background daemon thread fires every `flushQueueTimeoutMs` milliseconds. Handles small or infrequent writes.
3. **SHUTDOWN trigger** — `close()` calls `flush()` before terminating the background executor. Ensures no data is lost on graceful shutdown.

### Write-Behind Trade-Off

The write queue is **write-behind**: fragments are acknowledged immediately on `save()` but not persisted until the next flush. A JVM crash between `save()` and the next flush loses unflushed data. If durability is required, either:
- Use `flush()` explicitly after each critical write
- Use `CacheConfig.disabled()` for fully synchronous writes
- Reduce `flushQueueTimeoutMs` to a very short interval

---

## 4. Pack Files

### Format

Pack files use the `MDB_PACK` binary format (magic `0x4D44425F5041434B`):

```
[0..15]   Header: magic(8) + version(4) + fragment_count(4)
[16..N]   Index: fragment_count × 196-byte entries
[N..]     Data: fragment bytes concatenated
```

Each 196-byte index entry contains the snapshot/namespace/table/column/fragmentId strings (fixed-width), the data offset and size relative to the data section, and compression metadata.

### When Pack Files Are Written

A pack file is created instead of individual `.frag` files when:
1. `packingEnabled = true`
2. The flush batch contains at least `packMinFragments` fragments

When `packingEnabled = false` OR the batch is smaller than `packMinFragments`, fragments are written individually to the delegate store.

### Pack Index

`PackIndex` maintains an in-memory map of `fragmentPath → (packFile, dataOffset, dataSize)`. On `CachingFragmentStore` construction, it scans `basePath/_packs/` to rebuild the index from existing `.pack` files.

### Tuning Pack Files

| Use case | Recommended settings |
|----------|---------------------|
| High write throughput (bulk ingestion) | `packMinFragments=16`, `packMaxSizeBytes=64MB` |
| Transaction commit (each tx is a pack) | `packMinFragments=1`, `flushQueueMaxFragments=1` |
| Streaming writes (small fragments) | `packMinFragments=8`, `flushQueueTimeoutMs=200` |

---

## 5. Read Cache

The read cache uses an **LRU** (Least Recently Used) eviction policy backed by a `LinkedHashMap` with `accessOrder=true`. Eviction occurs when either:
- Entry count exceeds `readCacheMaxEntries`
- Total byte size exceeds `readCacheMaxBytes`
- An entry's age exceeds `readCacheTtlMs`

TTL is checked lazily on `get()` — expired entries are not proactively purged.

### Cache Invalidation

| Event | Effect |
|-------|--------|
| `save(fragment)` | Removes the old entry (write invalidates cache) |
| `delete(id)` | Removes the entry |
| Pack index lookup | Entry added on successful load |
| Delegate load | Entry added on successful load |

### When to Increase `readCacheMaxBytes`

- Repeated reads of the same fragments show high read latency
- JFR shows many `ssg.mdb.cache.CacheMiss` events with low `ssg.mdb.cache.CacheHit` events
- RSS growth is acceptable (cache competes with JVM heap for memory)

---

## 6. JFR Monitoring

The cache emits three JFR event types:

| Event | Category | Key Fields | When Emitted |
|-------|----------|-----------|--------------|
| `ssg.mdb.cache.CacheHit` | `MDB/Cache` | `fragmentPath`, `dataSizeBytes` | On read cache hit |
| `ssg.mdb.cache.CacheMiss` | `MDB/Cache` | `fragmentPath` | On read cache miss |
| `ssg.mdb.cache.Flush` | `MDB/Cache` | `fragmentCount`, `totalBytes`, `packed`, `packFile`, `trigger` | On write queue flush |

Enable in JFR configuration:
```java
Recording rec = new Recording();
rec.enable("ssg.mdb.cache.*");
rec.start();
```

Key ratios to track:
- **Cache hit ratio** = `CacheHit.count / (CacheHit.count + CacheMiss.count)` — target > 0.8 for read-heavy workloads
- **Flush frequency** — frequent TIMEOUT-triggered flushes with low `fragmentCount` suggest the queue is undersized relative to write rate
- **Pack efficiency** — `Flush.packed=true` means pack files are being written; `packed=false` means individual writes

---

## 7. Recommendations by Use Case

### Development Workstation
```java
CacheConfig.defaults()
```
All features enabled with conservative limits. Fast enough for development, low memory overhead.

### High Write Throughput
```java
CacheConfig.defaults()
    .withFlushQueueMaxFragments(256)
    .withFlushQueueTimeoutMs(1000L)
    .withPackingEnabled(true)
    .withPackMinFragments(16)
```
Large queue batches many writes into single pack files. Reduces iops significantly for bulk ingestion.

### Read-Heavy Workload
```java
CacheConfig.defaults()
    .withReadCacheMaxBytes(512L * 1024 * 1024)  // 512 MB
    .withReadCacheMaxEntries(50_000)
    .withReadCacheTtlMs(300_000L)  // 5 minutes
    .withWriteCacheEnabled(false)  // or keep enabled
```
Large read cache absorbs repeated reads. Disable write cache if writes are infrequent.

### Transaction-Heavy
```java
CacheConfig.defaults()
    .withPackingEnabled(true)
    .withPackMinFragments(1)       // every tx commit → one pack file
    .withFlushQueueMaxFragments(1) // flush immediately on commit
```
Each transaction commit becomes a single pack file. Provides natural grouping and recovery granularity.

### Low Memory / Embedded
```java
CacheConfig.defaults()
    .withReadCacheEnabled(false)
    // or
    .withReadCacheMaxBytes(16L * 1024 * 1024)  // 16 MB
    .withReadCacheMaxEntries(1000)
```
Disable or limit the read cache. The write queue is small by default.

### Baseline / Testing
```java
CacheConfig.disabled()
```
All caching off. Every `save()` and `load()` goes directly to the delegate. Use for performance baseline comparisons.

---

## 8. Expected Performance Characteristics

- **Write queue overhead**: Near-zero for the calling thread. Enqueue is a synchronized list append + map put. Background flush is async.
- **Read cache overhead**: One synchronised `LinkedHashMap.get()` per load. Sub-microsecond on modern JVMs.
- **Pack file write**: Sequential I/O — significantly faster than N individual random writes. Throughput scales with fragment size and batch size.
- **Pack file read (index lookup)**: Single `ConcurrentHashMap.get()` + `FileChannel.read()` at known offset. Comparable to reading an individual `.frag` file.
- **JFR event overhead**: Negligible when recording is disabled (JFR checks are branch-free on modern JVMs). Minimal when enabled.
