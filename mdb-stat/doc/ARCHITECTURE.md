# mdb-stat — Architecture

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
