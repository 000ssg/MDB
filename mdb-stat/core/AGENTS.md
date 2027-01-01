# mdb-stat/core — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Statistics implementations: `DefaultStatsRegistry`, `NoOpStatsRegistry`,
`StatsRegistryFactory`, `InstrumentedFragmentStore`, `StatsHttpHandler`.

## Module Invariants

- `InstrumentedFragmentStore` is a pure decorator — it must never alter the
  delegate's behaviour or error propagation.
- The no-op implementation returns real (non-null) objects for every getter so
  call sites need no `null` checks.
