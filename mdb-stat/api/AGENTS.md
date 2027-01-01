# mdb-stat/api — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Statistics interfaces and enums: `StatsRegistry`, `ServerStats`, `TxStats`,
`NodeStats`, `StatsSnapshot`, `StatsLevel`, `OpType`. Interfaces only — depends
only on `mdb-api`.

## Module Invariants

- No implementation logic; `NoOpStatsRegistry` lives in `mdb-stat/core`.
- `StatsLevel` semantics are fixed: MINIMAL = no-op, TRANSACTION = server +
  per-tx, NODE = + per-node.
