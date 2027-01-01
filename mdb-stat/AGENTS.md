# mdb-stat — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Optional, low-overhead statistics instrumentation: `mdb-stat/api` (interfaces,
`StatsLevel`, `OpType`) and `mdb-stat/core` (implementations,
`InstrumentedFragmentStore` decorator, `StatsHttpHandler`).

This aggregator owns the `doc/` tier for both sub-modules.

## Module Invariants

- At `StatsLevel.MINIMAL`, `StatsRegistryFactory.create()` returns
  `NoOpStatsRegistry` — true no-ops, no counter allocation, zero call-site
  `null` checks.
- Fully enabled = one `AtomicLong.incrementAndGet()` per fragment operation.
- `StatsSnapshot` is intentionally non-transactionally-consistent (monitoring
  quality) — do not "fix" the read-then-copy walk.
