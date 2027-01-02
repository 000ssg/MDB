# mdb-stat-core — Implementations

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.3.0-SNAPSHOT](https://img.shields.io/badge/version-0.3.0-SNAPSHOT-orange)
![Tests 33](https://img.shields.io/badge/tests-33-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

## Key Classes

| Class                      | Description                                                      |
|----------------------------|------------------------------------------------------------------|
| `DefaultStatsRegistry`     | Full implementation with `ConcurrentHashMap` per-tx / per-node  |
| `NoOpStatsRegistry`        | All methods return non-null no-ops; snapshot is always empty     |
| `StatsRegistryFactory`     | `create(StatsLevel)` — picks the right implementation            |
| `InstrumentedFragmentStore`| Decorator; records every op into `serverStats().recordOp()`      |
| `StatsHttpHandler`         | `HttpHandler` for `GET /stats` and `GET /stats/reset`            |

## InstrumentedFragmentStore

Wrap any `FragmentStore` to gain automatic server-side counter updates:

```java
StatsRegistry stats = StatsRegistryFactory.create(StatsLevel.TRANSACTION);
FragmentStore instrumented = new InstrumentedFragmentStore(rawStore, stats);
```

Every `load`, `save`, `delete`, `vacuum`, and `drop` call updates the appropriate
`ServerStats` counters via the lock-free `AtomicLong` operations.

## StatsHttpHandler Endpoints

| Path           | Method | Response                                     |
|----------------|--------|----------------------------------------------|
| `/stats`       | GET    | 200 JSON of all counters from current snapshot |
| `/stats/reset` | GET    | 200 JSON `{"status":"reset"}` after resetting |
| anything else  | any    | 404                                          |

## Thread Safety

`DefaultStatsRegistry` is fully thread-safe:
- All counter fields are `AtomicLong`.
- Per-tx / per-node maps are `ConcurrentHashMap` with `computeIfAbsent` creation.
- `reset()` replaces the maps atomically via a fresh `volatile` field write.
