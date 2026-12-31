# mdb-stat — Architecture

## Purpose

`mdb-stat` provides optional, low-overhead statistics instrumentation. It is structured as two
sub-modules: `mdb-stat/api` (interfaces) and `mdb-stat/core` (implementations).

Instrumentation overhead when fully enabled: one `AtomicLong.incrementAndGet()` per fragment
operation. When `StatsLevel.MINIMAL` is used, `NoOpStatsRegistry` is returned — all operations
become true no-ops with no counter allocation.

## Counter Hierarchy

```
StatsRegistry
  └── ServerStats       (always present)
  └── TxStats[txId]     (TRANSACTION+ level only)
  └── NodeStats[nodeId] (NODE level only)
```

## Integration Points

`InstrumentedFragmentStore` wraps any `FragmentStore`:

```
save(f)   → delegate.save(f)   → serverStats.recordOp(SAVE, bytes, 1)
load(id)  → delegate.load(id)  → serverStats.recordOp(LOAD, bytes, 1)
vacuum()  → delegate.vacuum()  → serverStats.recordOp(VACUUM, ...)
drop()    → delegate.drop()    → serverStats.recordOp(DROP, ...)
```

Higher-level components can inject counters directly:

```
MasterCoordinator (mdb-distributed) → nodeStats(nodeId).deltasPushed++
DistributedTxHandler → serverStats.txCommitted++ / txRolledBack++
```

## Module Dependencies

```mermaid
graph TD
  A[mdb-stat/core] --> B[mdb-stat/api]
  A --> C[mdb-core]
  B --> D[mdb-api]
```

## No-Op Pattern

At `MINIMAL` level, `StatsRegistryFactory.create()` returns `NoOpStatsRegistry`.
The no-op implementation satisfies all interfaces with real (non-null) objects but
uses a single shared `AtomicLong zero` that is never read by any business logic.
This means:

- No `null` checks needed at call sites.
- JIT can inline and eliminate the no-op increment.
- Switching levels requires only recreating the registry.

## Snapshot Design

`StatsSnapshot` is a `record` wrapping an immutable `Map<String,Long>`.
`DefaultStatsRegistry.snapshot()` reads each `AtomicLong` once and copies into a
`HashMap` before sealing it with `Map.copyOf`. No locks are held during the walk,
so counters captured in the snapshot may be slightly inconsistent under concurrent
updates — this is intentional (monitoring quality, not transactional consistency).

## Sub-modules

### mdb-stat/api (interfaces)

| Type | Role |
|------|------|
| `StatsRegistry` | Interface: `serverStats()`, `txStats(String)`, `nodeStats(String)`, `snapshot()`, `level()`, `reset()` |
| `ServerStats` | Counters for ops, bytes read/written, fragments read/written, vacuum, search, drop |
| `TxStats` | Counters per-transaction ID: rows inserted/modified/deleted/upserted, conflict count |
| `NodeStats` | Counters per node ID: messages sent/received, bytes transferred |
| `StatsSnapshot` | Immutable map of `String → long` counter values at a point in time |
| `StatsLevel` | Enum: MINIMAL (no-op), TRANSACTION (server + per-tx), NODE (server + per-tx + per-node) |
| `OpType` | Enum: LOAD, SAVE, DELETE, EXISTS, SEARCH, VACUUM, DROP |

### mdb-stat/core (implementations)

| Type | Role |
|------|------|
| `DefaultStatsRegistry` | Full implementation; `ConcurrentHashMap<String, TxStats>` per tx ID |
| `NoOpStatsRegistry` | Null implementation; all get methods return no-op sentinels; snapshot is empty map |
| `StatsRegistryFactory` | `create(StatsLevel)`: returns `NoOpStatsRegistry` for MINIMAL, else `DefaultStatsRegistry` |
| `InstrumentedFragmentStore` | `FragmentStore` decorator; calls `stats.serverStats().recordOp()` on each operation |
| `StatsHttpHandler` | Simple HTTP endpoint for stats snapshot (e.g., for monitoring agents) |

## Test Suites

Tests are in `mdb-stat/core/src/test/java/ssg/mdb/stat/core/`:
- `NoOpStatsTest` — all methods non-null, recordOp no-throw, snapshot empty
- `ServerStatsTest` — load/save/vacuum increment, snapshot keys, accumulation
- `TxStatsTest` — per-tx counters
- `StatsLevelTest` — factory returns correct impl for each level
- `InstrumentedFragmentStoreTest` — load/save/delete/exists stats, null guard, factory
