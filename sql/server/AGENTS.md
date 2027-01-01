# sql/server — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Server-side SQL utilities: `RowIdEncoder` (canonical row ID encode/decode) and
`SchemaChangePublisher` (DDL change events).

## Module Invariants

- `RowIdEncoder` is the single canonical row ID utility — new encode/decode
  logic goes here, not inline.
- `SchemaChangePublisher` is a decorator over `SchemaEditor`; listeners are
  optional and must not break the DDL call path.
