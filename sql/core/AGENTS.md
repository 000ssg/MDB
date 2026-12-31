# sql/core — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

SQL bridge implementations: `ColumnStoreRowStore`, `MdbSchemaView`/`MdbSchemaEditor`,
`DefaultSqlTypeRegistry`, `BufferingStreamIngester`.

## Module Invariants

- DECIMAL values encode via `ColumnValueEncoder` (mdb-api) — the 3-segment
  comparable layout, never floating point.
- `MdbSchemaView` skips `_`-prefixed directories (reserved) when walking the
  base path.
- `BufferingStreamIngester` holds a per-table `ReentrantLock` and auto-flushes
  at `rowsPerFragment`; the `_ts` column is always first.
