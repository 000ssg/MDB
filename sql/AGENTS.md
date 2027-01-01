# sql (mdb-sql) — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

SQL engine bridge: maps row-oriented operations onto MDB's columnar fragment
model. It is **not a SQL parser** — it provides typed CRUD APIs (`RowStore`,
`SchemaView`/`SchemaEditor`, `SqlTypeRegistry`, `StreamIngester`) that a SQL
engine (PEX-SQL) or other row-oriented client calls.

## Sub-modules

| Module | Contents |
|--------|----------|
| `sql/api` | Contracts only: `RowStore`, `SchemaView`, `SchemaEditor`, `SqlTypeRegistry`, `StreamIngester` |
| `sql/core` | Implementations: `ColumnStoreRowStore`, `MdbSchemaView`/`Editor`, `DefaultSqlTypeRegistry`, `BufferingStreamIngester` |
| `sql/server` | Server-side utilities: `RowIdEncoder`, `SchemaChangePublisher` |

This aggregator owns the `doc/` tier for all three sub-modules.

## Module Invariants

- No new persistence formats and no IPC — delegates entirely to `FragmentStore`.
- Row ID convention is fixed: `rowId = (fragmentId << rowBits) | rowIndex`,
  `rowBits` from the first `unique=true` column's `ColumnDescriptor.rowBits()`
  (default 32). `RowIdEncoder` (sql/server) is canonical.
- DECIMAL values use the 3-segment comparable encoding from
  `ColumnValueEncoder` (mdb-api) — not floating point.
- `BufferingStreamIngester` prepends a `_ts LONG` column (epoch ms) to every
  ingested table.
