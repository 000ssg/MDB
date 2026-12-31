# sql/api — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

SQL bridge contracts: `RowStore`, `RowScanResult`, `SchemaView`, `SchemaEditor`,
`SqlTypeRegistry`, `StreamIngester`. Zero implementation — depends only on
`mdb-api`.

## Module Invariants

- Interfaces and value types only; no logic.
- The parent `sql/AGENTS.md` owns the bridge-level invariants (row ID
  convention, no new persistence formats).
