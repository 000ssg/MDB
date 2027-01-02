# mdb-cache — Fragment Caching Layer

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.3.0-SNAPSHOT](https://img.shields.io/badge/version-0.3.0-SNAPSHOT-orange)
![Tests 34](https://img.shields.io/badge/tests-34-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

Write-behind queue, read LRU cache, and pack-file support for any `FragmentStore`.

> See [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) for component rationale and design decisions.

## Components

| Class | Role |
|-------|------|
| `CachingFragmentStore` | Decorator wrapping any `FragmentStore` with write-behind and read caching |
| `CacheConfig` | Immutable configuration record |
| `FragmentWriteCache` | Internal write-behind queue with background flush thread |
| `FragmentReadCache` | Internal LRU cache with size, entry count, and TTL eviction |
| `PackFileWriter` | Writes multiple fragments to a single `.pack` file |
| `PackFileReader` | Reads fragments from a `.pack` file by id or bulk |
| `PackIndex` | In-memory map from fragment path to pack file location |

## Configuration

```java
CacheConfig config = CacheConfig.defaults()
    .withFlushQueueMaxFragments(64)
    .withFlushQueueTimeoutMs(500)
    .withPackingEnabled(true)
    .withPackMinFragments(4)
    .withReadCacheMaxEntries(10_000)
    .withReadCacheMaxBytes(128L * 1024 * 1024)
    .withReadCacheTtlMs(60_000);

FragmentStore store = new CachingFragmentStore(delegate, config, basePath);
```

## Pack File Format

Pack files group multiple fragments into one file to reduce I/O operations.
The format is identical between Java and C++ implementations.

| Region | Size | Content |
|--------|------|---------|
| Header | 16 bytes | magic(8) + version(4) + count(4) |
| Index | count × 196 bytes | per-fragment path fields and data location |
| Data | variable | concatenated fragment bytes (no padding) |

See `PackFormat.java` for exact byte offsets.

## C++ Parity

The C++ `mdb-server` implements the same caching semantics in `CachingFragmentStore` (C++),
configured via CLI flags `--cache-write`, `--cache-read`, and related options. Both
implementations write and read `.pack` files in the same binary format, so they can coexist
on the same storage directory.

## Tuning Guide

See `doc/CACHING.md` at the repository root for detailed configuration guidance.
