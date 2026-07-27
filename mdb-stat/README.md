# mdb-stat — Statistics Layer

Optional pull-API in-memory statistics for MDB. Counters are `AtomicLong`-based (lock-free).
At `MINIMAL` level the implementation is entirely no-op — zero overhead on the hot path.

> See [CODE_OVERVIEW.md](doc/CODE_OVERVIEW.md) for goals, component rationale, and known issues.

## Stats Levels

| Level         | Server counters | Per-TX counters | Per-node counters |
|---------------|-----------------|-----------------|-------------------|
| `MINIMAL`     | no-op           | no-op           | no-op             |
| `TRANSACTION` | live            | live            | no-op             |
| `NODE`        | live            | live            | live              |

## Key Classes

| Class / Interface          | Module         | Description                                      |
|----------------------------|----------------|--------------------------------------------------|
| `StatsRegistry`            | mdb-stat-api   | Central registry — server, tx, node stats        |
| `ServerStats`              | mdb-stat-api   | Server-wide op/byte/fragment counters            |
| `TxStats`                  | mdb-stat-api   | Per-transaction row/fragment counters            |
| `NodeStats`                | mdb-stat-api   | Per-node delta/sync counters (distributed)       |
| `StatsSnapshot`            | mdb-stat-api   | Immutable point-in-time counter map              |
| `StatsRegistryFactory`     | mdb-stat-core  | Creates the right impl for a given `StatsLevel`  |
| `DefaultStatsRegistry`     | mdb-stat-core  | Full-fidelity `ConcurrentHashMap`-backed impl    |
| `NoOpStatsRegistry`        | mdb-stat-core  | Zero-overhead no-op for `MINIMAL` level          |
| `InstrumentedFragmentStore`| mdb-stat-core  | `FragmentStore` decorator that records ops       |
| `StatsHttpHandler`         | mdb-stat-core  | `GET /stats` → JSON snapshot                     |

## Quick Usage

```java
StatsRegistry stats = StatsRegistryFactory.create(StatsLevel.TRANSACTION);
FragmentStore store = new InstrumentedFragmentStore(baseStore, stats);

// ... use store normally ...

StatsSnapshot snap = stats.snapshot();
System.out.println("Bytes read: "    + snap.get("server.bytesRead"));
System.out.println("TX committed: "  + snap.get("server.txCommitted"));
```

## HTTP Endpoint

```java
HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
server.createContext("/stats", new StatsHttpHandler(stats));
server.start();
// GET http://localhost:8080/stats       → JSON counters
// GET http://localhost:8080/stats/reset → resets counters
```

## Module Layout

```
mdb-stat/
  api/    — interfaces, enums, StatsSnapshot record
  core/   — implementations, InstrumentedFragmentStore, StatsHttpHandler
  doc/    — architecture and requirements
```
