# mdb-core — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Logical database structure manager: in-memory schema (namespaces, tables,
columns, fragments, snapshots) and `ColumnDataManager` I/O orchestration,
delegating all persistence to the injected `FragmentStore`.

## Key Classes

| Class | Role |
|-------|------|
| `DatabaseImpl` | Top-level façade: registries + `ColumnDataManager`; create/drop/scan/snapshot |
| `ColumnDataManager` | Splits column data into fragments on write; reassembles on read |
| `FragmentRegistry` | `(snapshot, ns, table, col)` → fragment indices (thread-safe) |
| `NamespaceRegistry` / `SnapshotRegistry` | Schema hierarchy / active snapshot names |
| `TypeValidator` | Validates fragment data against `ColumnDescriptor` constraints |
| `JsonTableDescriptorStore` | `TableDescriptorStore` backed by `_schema.json` files |

## Module Invariants

- No compression or transaction logic here — those are injected as
  `FragmentStore` decorators.
- Snapshots copy registry metadata only, never data files.
- Multi-step operations (e.g. `createSnapshot`) are not atomic across the three
  registries; callers serialize at the application level.
