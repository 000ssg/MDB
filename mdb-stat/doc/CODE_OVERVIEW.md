# mdb-stat — Code Overview

See also: [Top-level overview](../docs/CODE_OVERVIEW.md)

## Purpose

`mdb-stat` provides optional, low-overhead statistics instrumentation. It is structured as two
sub-modules: `mdb-stat/api` (interfaces) and `mdb-stat/core` (implementations).

Instrumentation overhead when fully enabled: one `AtomicLong.incrementAndGet()` per fragment
operation. When `StatsLevel.MINIMAL` is used, `NoOpStatsRegistry` is returned — all operations
become true no-ops with no counter allocation.

## Sub-module: mdb-stat/api

| Type | Role |
|------|------|
| `StatsRegistry` | Interface: `serverStats()`, `txStats(String)`, `nodeStats(String)`, `snapshot()`, `level()`, `reset()` |
| `ServerStats` | Counters for ops, bytes read/written, fragments read/written, vacuum, search, drop |
| `TxStats` | Counters per-transaction ID: rows inserted/modified/deleted/upserted, conflict count |
| `NodeStats` | Counters per node ID: messages sent/received, bytes transferred |
| `StatsSnapshot` | Immutable map of `String → long` counter values at a point in time |
| `StatsLevel` | Enum: MINIMAL (no-op), TRANSACTION (server + per-tx), NODE (server + per-tx + per-node) |
| `OpType` | Enum: LOAD, SAVE, DELETE, EXISTS, SEARCH, VACUUM, DROP |

## Sub-module: mdb-stat/core

| Type | Role |
|------|------|
| `DefaultStatsRegistry` | Full implementation; `ConcurrentHashMap<String, TxStats>` per tx ID |
| `NoOpStatsRegistry` | Null implementation; all get methods return no-op sentinels; snapshot is empty map |
| `StatsRegistryFactory` | `create(StatsLevel)`: returns `NoOpStatsRegistry` for MINIMAL, else `DefaultStatsRegistry` |
| `InstrumentedFragmentStore` | `FragmentStore` decorator; calls `stats.serverStats().recordOp()` on each operation |
| `StatsHttpHandler` | Simple HTTP endpoint for stats snapshot (e.g., for monitoring agents) |

## Tests

Tests are in `mdb-stat/core/src/test/java/ssg/mdb/stat/core/`:
- `NoOpStatsTest` — 6 tests: all methods non-null, recordOp no-throw, snapshot empty
- `ServerStatsTest` — 5 tests: load/save/vacuum increment, snapshot keys, accumulation
- `TxStatsTest` — 6 tests: per-tx counters
- `StatsLevelTest` — 5 tests: factory returns correct impl for each level
- `InstrumentedFragmentStoreTest` — 11 tests: load/save/delete/exists stats, null guard, factory
