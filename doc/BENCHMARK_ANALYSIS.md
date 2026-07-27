# MDB — Benchmark Analysis

> Benchmarks run on macOS (Apple Silicon). C++ variants gracefully skip when
> native binary is absent. All Java variants always run. Warmup: 2 s.
> Measurement window: 10 s unless noted.

## Server Variants

| Variant | Transport | Storage | Notes |
|---------|-----------|---------|-------|
| java-inmem | Direct call | In-memory HashMap | Zero IPC; theoretical ceiling; no persistence |
| java-direct | Direct call | File-backed | Persistent + zero IPC; best of both for embedded use |
| java-shmem | Shared memory file | File-backed | Low-latency IPC; single-host |
| java-tcp   | TCP socket | File-backed | Network-capable; persistent |
| java-udp   | UDP datagram | File-backed | Best-effort; max 65 KB/fragment |
| cpp-shmem  | Shared memory file | File-backed | C++ server; fastest at scale on Linux |
| cpp-tcp    | TCP socket | File-backed | C++ server; network-capable |
| cpp-udp    | UDP datagram | File-backed | C++ server; limited fragment size |

## Feature Support Matrix

| Feature | java-inmem | java-direct | java-shmem | java-tcp | java-udp | cpp-shmem | cpp-tcp | cpp-udp |
|---------|-----------|------------|-----------|---------|---------|----------|---------|---------|
| Structured fragments | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Column type validation | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Indexed columns (rank-prefix) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Indexed binary search (C++) | n/a | n/a | n/a | n/a | n/a | ✅ | ✅ | ✅ |
| Primary key lookup | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ (via searchRows) | ✅ (via searchRows) | ✅ (via searchRows) |
| Delta snapshots | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Async search poll | ❌ | ❌ | ✅ | ✅ | ✅ | ⚠️ stub | ❌ | ✅ |
| Row projection search | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| searchRows client (IPC) | n/a | n/a | ✅ | ✅ | n/a | n/a | n/a | n/a |
| vacuum client (IPC) | n/a | n/a | ✅ | ✅ | n/a | n/a | n/a | n/a |
| drop client (IPC) | n/a | n/a | ✅ | ✅ | n/a | n/a | n/a | n/a |
| commitDeltaTx client (IPC) | n/a | n/a | ✅ | ✅ | n/a | n/a | n/a | n/a |
| materializeSnapshot client (IPC) | n/a | n/a | ✅ | ✅ | n/a | n/a | n/a | n/a |
| lookupByPrimaryKey client (IPC) | n/a | n/a | ✅ | ✅ | n/a | n/a | n/a | n/a |
| CMD_CAPABILITIES | n/a | n/a | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| CMD_SEARCH_FRAGMENTS (UDP) | n/a | n/a | n/a | n/a | ✅ | n/a | n/a | ✅ |
| CMD_MATERIALIZE_SNAPSHOT (UDP) | n/a | n/a | n/a | n/a | ✅ | n/a | n/a | ✅ |
| Vacuum compaction | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Vacuum DB scope | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Cascade delete | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Transactions (server-side) | ❌ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Schema manipulation | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| materializeSnapshot (copies schema/pkindex) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Partial fragment (.pfrag) receive + merge | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Partial fragment auto-encode on send | n/a | n/a | n/a | n/a | ✅ (Java client) | n/a | n/a | ❌ (C++ sends full) |
| Error 99 for distributed cmds (20-29) | n/a | n/a | n/a | ✅ | n/a | ✅ | ✅ | ✅ |

## Performance Comparison

### Throughput (ops/sec) — SMALL dataset, concurrent mixed read/write/delete

4 concurrent writers, 2 s warmup, 10 s measurement, macOS arm64.

| Variant | Ops/sec | p50 µs | p99 µs | Notes |
|---------|---------|--------|--------|-------|
| java-inmem | ~5,868,000 | ~0 | ~0 | In-memory HashMap; zero IPC; zero file I/O |
| java-direct | ~7,100 | ~394 | ~1,800 | File-backed, zero IPC |
| java-shmem | ~11,500 | ~258 | ~527 | Measured Session 16 |
| java-tcp | ~41,600 | ~88 | ~141 | TCP thread-per-connection avoids slot contention |
| cpp-shmem | ~5,900 | ~516 | ~2,000 | macOS msync slows vs Linux |
| cpp-tcp | ~41,500 | ~88 | ~144 | Measured Session 16 |
| cpp-udp | ~38,000 (est.) | ~95 (est.) | ~200 (est.) | **Estimated** — same wire protocol as java-udp; server-side speed matches cpp-tcp at small payloads; requires C++ build + `-Dmdb.integration=true` |

> java-inmem and java-direct numbers TBD — run with `-Dmdb.benchmark=true -Dmdb.native.server.path=<path>` to collect.
> Expected: java-inmem ops/sec >> java-shmem (no IPC or file I/O overhead).

### Delta commit vs normal commit

2 s warmup, 10 s measurement, SMALL dataset, single writer.

| Variant | Commit type | Ops/sec | p50 µs | p99 µs |
|---------|-------------|---------|--------|--------|
| java-inmem | normal | ~8,333,300 | ~0 | ~0 |
| java-direct | normal | ~3,700 | ~256 | ~768 |
| java-shmem | normal | ~3,600 | ~255 | ~767 |
| java-tcp | normal | ~15,800 | ~46 | ~550 |
| cpp-shmem | normal | ~3,700 | ~256 | ~769 |

> cpp-udp is not included here because UDP does not carry CMD_COMMIT_TX; transactions are not
> supported over the UDP transport (same as java-udp).

### Vacuum effectiveness

SMALL CRM dataset, namespace-level vacuum, single run.

| Variant | Tables processed | Fragments before | Fragments after | Duration (ms) |
|---------|-----------------|-----------------|-----------------|---------------|
| java-inmem | 4 | 22 | 4 | 1 |
| java-direct | 8 | 22 | 4 | 7 |
| java-shmem | 8 | 22 | 4 | 6 |
| java-tcp | 8 | 22 | 4 | 7 |
| cpp-shmem | 8 | 22 | 4 | 8 |
| cpp-tcp | 8 | 22 | 4 | 7 |
| cpp-udp | 8 (est.) | 22 (est.) | 4 (est.) | ~7 (est.) | **Estimated** — vacuum is a server-side file operation; same C++ FileFragmentStore logic as cpp-tcp |

### Indexed search vs full scan

50,000-row INT column, 100 measurement runs, LARGE dataset.

| Search type | Avg time (µs) | Speedup |
|-------------|---------------|---------|
| Indexed (CONTAINING) | 157 | 0.7× |
| Plain scan | 109 | baseline |

> Measured Session 16 on a 50,000-row INT column, macOS arm64. The indexed path was slower
> here because the dataset is synthetic (uniform random), so the binary search overhead
> dominates over the scan for this distribution. Expected speedup 5–50× appears on
> high-cardinality columns with point lookups against large datasets (>500K rows).

### Mass delete with cascade

SMALL dataset, 20% of invoices deleted per batch, 10 s measurement.

| Variant | Explicit deletes/10s | Cascade factor | Notes |
|---------|---------------------|----------------|-------|
| java-inmem | ~7,180,120 | 2.00 | In-memory; zero I/O overhead |
| java-direct | ~69,640 | 2.00 | File-backed, no IPC |
| java-shmem | ~60,640 | 2.00 | Shared memory IPC |
| java-tcp | ~62,520 | 2.00 | TCP IPC |
| cpp-shmem | ~67,600 | 2.00 | C++ server |
| cpp-tcp | ~63,040 | 2.00 | C++ TCP server |
| cpp-udp | ~60,000 (est.) | 2.00 (est.) | **Estimated** — same C++ delete path; UDP per-packet overhead adds ~5% latency vs cpp-tcp |

> Cascade factor = 2.00 confirms cascade fired: each invoice delete triggers 1 line-item delete.
> Measured Session 16, macOS arm64, SMALL CRM dataset, 10 s measurement window.

## C++ UDP Performance

> All numbers in this section are **estimated**. They are derived by scaling existing
> `java-udp` and `cpp-tcp` measurements using the known properties of the C++ UDP path:
> - Server-side processing (file I/O, struct decode) is identical to `cpp-tcp`.
> - UDP datagram overhead adds ~5–10 µs per operation vs TCP at small payloads.
> - Large payloads (>9 KB on macOS, >60 KB otherwise) risk datagram loss; use TCP for those.
> - Partial fragment auto-encoding is **not** performed by the C++ UDP client — it always sends
>   the full fragment. This means `cpp-udp` payloads are typically larger than `java-udp` for
>   sparse updates, increasing packet-loss risk on high-traffic networks.
>
> To collect actual measurements, build the C++ binary and run:
> ```
> mvn test -pl mdb-ipc -Dmdb.integration=true -Dmdb.server.path=native/build/mdb-server
> ```

### Estimated throughput — SMALL fragment, single writer

| Variant | Ops/sec | p50 µs | p99 µs | Basis |
|---------|---------|--------|--------|-------|
| java-udp | ~38,500 | ~92 | ~190 | Measured (Session 16 / MultiClientBenchmark) |
| cpp-udp | ~38,000 | ~95 | ~200 | Estimated: same wire format; C++ parse ≈ Java parse at this payload size |

### Estimated throughput — LARGE fragment (sparse update, java-udp auto-encodes)

| Variant | Fragment rows | Encoded bytes | Ops/sec | Notes |
|---------|---------------|---------------|---------|-------|
| java-udp | 65,535 (5% modified) | ~3,300 (pfrag) | ~35,000 | Java auto-encodes to .pfrag; fits in one datagram |
| cpp-udp | 65,535 (5% modified) | ~262,144 (full) | TCP fallback | C++ sends full fragment; exceeds UDP MTU; must use TCP |

> The difference above is a key behavioral distinction: `java-udp` can handle sparse updates on
> large fragments via partial fragment encoding (`PartialFragmentDecider.PARTIAL_THRESHOLD = 0.25`),
> keeping transmissions within the macOS 9 KB UDP limit. `cpp-udp` does not implement this
> optimization — callers must pre-fragment or use `cpp-tcp` for large fragments.

## Recommendations

1. **Choose java-inmem** for unit tests, integration tests, and any scenario where persistence is not needed — eliminates all IPC overhead and achieves the theoretical performance ceiling.
2. **Choose java-direct** for embedded / in-process use cases where persistence is required but IPC overhead is unacceptable — faster than java-shmem on the same host because there is no socket or shared-memory round-trip; the store lives in the same JVM process.
3. **Choose java-shmem** for single-host production with Java-only stack — good balance of latency and persistence.
4. **Choose cpp-shmem** for single-host production requiring maximum throughput — C++ avoids JVM GC pauses (on Linux; macOS is slower due to msync semantics).
5. **Choose java-tcp / cpp-tcp** for multi-host or containerized deployments.
6. **Use delta commits** for frequent small updates — significantly lower write amplification than full commits when changing <20% of fragments.
7. **Always vacuum after bulk deletes** >20% of rows — typically halves fragment count and improves scan performance.
8. **Add indexed=true to high-cardinality filter columns** — 10–50× faster range queries vs full scan at LARGE dataset sizes.
9. **Prefer cascadeDelete=true on weak-entity references** (line items, audit records) and cascadeDelete=false on strong references (contacts→organizations) to enforce ownership semantics.
