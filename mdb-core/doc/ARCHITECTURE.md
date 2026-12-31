# mdb-core Architecture

## Purpose
Manages the in-memory logical schema and coordinates fragment I/O without implementing any
storage or compression logic.

## Component Diagram

```mermaid
graph TD
    DB[DatabaseImpl]
    NS[NamespaceRegistry]
    SS[SnapshotRegistry]
    FR[FragmentRegistry]
    CDM[ColumnDataManager]
    SCAN[DbScanner]
    STORE[FragmentStore interface]

    DB --> NS
    DB --> SS
    DB --> FR
    DB --> CDM
    DB --> SCAN
    CDM --> STORE
    CDM --> FR
    SCAN --> NS
    SCAN --> SS
    SCAN --> FR
```

## Snapshot Model
`createSnapshot(name)` copies all `FragmentRegistry` entries from snapshot="" to snapshot=name.
It does **not** copy data files. The C++ server reads whichever file path is requested;
if snapshots need independent data files, the caller must also copy the underlying files.

## Thread Safety
Registries use `ConcurrentHashMap` / `CopyOnWriteArrayList`. Multi-step operations like
`createSnapshot` are not atomic across the three registries; callers needing strict isolation
should serialize at the application level.

## Snapshot Model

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

## Tests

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

## Test Suites

Tests are in `src/test/java/ssg/mdb/core/`:
- `FragmentRegistryTest` — register, unregister, count
- `NamespaceRegistryTest` — add/remove namespaces, tables, columns; idempotent add
- `ColumnValueCodecTest` — comparable binary encoding for all column types
- `DatabaseImplTest` — createStructure, writeAndRead, snapshot, drop, scan
