# mdb-stat — Requirements

## Functional Requirements

| ID | Requirement                                                                 | Status    |
|----|-----------------------------------------------------------------------------|-----------|
| R1 | Pull-API in-memory counters accessible at any time without DB I/O           | ✅ Done   |
| R2 | Zero overhead at `MINIMAL` level — no maps, no real increments              | ✅ Done   |
| R3 | Per-transaction counters at `TRANSACTION`+ level, keyed by tx ID            | ✅ Done   |
| R4 | Per-node counters at `NODE` level, keyed by node ID                         | ✅ Done   |
| R5 | HTTP `/stats` endpoint returning JSON snapshot                              | ✅ Done   |

## Non-Functional Requirements

| ID  | Requirement                                                                 | Status    |
|-----|-----------------------------------------------------------------------------|-----------|
| NF1 | Thread-safe: all counters are `AtomicLong`; maps are `ConcurrentHashMap`   | ✅ Done   |
| NF2 | No changes to any existing Java module except root `pom.xml`               | ✅ Done   |
| NF3 | Pure Java — no native, no reflection, no classpath hacks                   | ✅ Done   |

## Design Decisions

### NoOp Pattern
A dedicated `NoOpStatsRegistry` (rather than null guards or conditional increments at each call
site) keeps the hot path clean and allows the JIT to eliminate dead code when level is `MINIMAL`.

### AtomicLong over synchronized
`AtomicLong` provides lock-free CAS increments. Under high fragment throughput, this avoids
contention that a `synchronized` block or `LongAdder` reset cycle would introduce.

### Decorator vs. Hooks
`InstrumentedFragmentStore` uses the Decorator pattern rather than aspect-oriented hooks.
This keeps dependencies explicit, makes wrapping optional, and avoids byte-code manipulation.

### Snapshot Consistency
The snapshot is a best-effort read of all counters — no global lock is held. For monitoring
dashboards this is sufficient; transactionally consistent snapshots are not a requirement.

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
(nested sub-modules — this aggregator owns their `doc/` tier)

- mdb-stat/core: LINE floor 45 % (baseline 47.11 %).
- mdb-stat/api: contract-only (no in-module tests) — the gate skips it.
- Floors live in root `build.gradle.kts` `coverageFloors`; ledger: root `doc/plans/coverage/WIP_COVERAGE.md`.
