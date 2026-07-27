# mdb-core — Code Overview

See also: [Top-level overview](../docs/CODE_OVERVIEW.md)

## Purpose

`mdb-core` is the logical database structure manager. It knows nothing about compression,
transactions, or wire formats — those are injected as `FragmentStore` decorators. Its sole
responsibility is maintaining the in-memory schema (namespaces, tables, columns, fragments,
snapshots) and delegating I/O to the injected `FragmentStore`.

## Components

| Class | Role |
|-------|------|
| `DatabaseImpl` | Top-level façade: owns all registries and `ColumnDataManager`; provides create/drop/scan/snapshot operations |
| `ColumnDataManager` | Splits column data into fragments on write; reassembles on read; uses `FragmentRegistry` for fragment indices |
| `FragmentRegistry` | Thread-safe map `(snapshot, ns, table, col)` → `List<Long>` (fragment indices) via `ConcurrentHashMap` + `CopyOnWriteArrayList` |
| `NamespaceRegistry` | Schema hierarchy map: `ns → table → columns`; `ConcurrentHashMap` at every level |
| `SnapshotRegistry` | `CopyOnWriteArrayList<String>` of active snapshot names |
| `DbScanner` / `DbScanResult` | Walk all registered fragments and return a structured result tree |
| `TypeValidator` | Validates fragment data against `ColumnDescriptor` constraints (nullable, minValue/maxValue, maxLength, REFERENCE integrity) |
| `JsonTableDescriptorStore` | `TableDescriptorStore` backed by `_schema.json` files; falls back to live snapshot when tx-snapshot schema is absent |

## Snapshot Model

`createSnapshot(name)` copies `FragmentRegistry` entries for the `""` (live) snapshot into `name`.
No data files are copied — the snapshot is a metadata pointer to already-existing `.frag` files.
This is near-instant and space-free but means snapshots share physical files; dropping a snapshot
does not delete the data if another snapshot still references the same fragments.

## Data Flow

```
writeColumn("ns", "tbl", "col", data, rowSizeBytes)
  → splits data into fragments of rowsPerFragment rows
  → store.save(Fragment(fragmentId, slice)) for each
  → registry.register(fragmentId)

readColumn("ns", "tbl", "col")
  → registry.fragmentIndices(…)  → [0, 1, 2, …]
  → store.load(fragmentId) for each
  → concatenate byte arrays → return
```

## Tests

Tests are in `src/test/java/ssg/mdb/core/`:
- `FragmentRegistryTest` — register, unregister, count
- `NamespaceRegistryTest` — add/remove namespaces, tables, columns; idempotent add
- `ColumnValueCodecTest` — comparable binary encoding for all column types
- `DatabaseImplTest` — createStructure, writeAndRead, snapshot, drop, scan

## Latent Issue

`ColumnDataManager.writeColumn()` uses an `int` loop counter for fragment index but creates
`FragmentId` with `long`. For columns with more than ~2 billion fragments (> 140 trillion rows),
the loop would silently overflow. Fix: change loop variable to `long`.
