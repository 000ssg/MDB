# mdb-core — Logical Database Structure Manager

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 72](https://img.shields.io/badge/tests-72-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Manages the in-memory logical database structure: namespaces, tables, columns, snapshots,
and fragment metadata. Delegates all I/O to an injected `FragmentStore`.

> See [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) for component rationale and design decisions.

## Key Classes

| Class | Description |
|-------|-------------|
| `DatabaseImpl` | Top-level manager: create/drop namespaces, tables, columns, snapshots; delegates to registries |
| `ColumnDataManager` | Fragment-level read/write: splits column data into fragments on write, reassembles on read |
| `DbScanner` | Walks the full database structure and returns a `DbScanResult` |
| `FragmentRegistry` | Thread-safe index: (snapshot, ns, table, col) → fragment indices |
| `NamespaceRegistry` | Thread-safe schema: ns → table → column list |
| `SnapshotRegistry` | Thread-safe snapshot name list |
| `DbScanResult` | Immutable nested record: namespaces → tables → columns with fragment counts |

## Usage

```java
var store = new JniFragmentStore(config);  // or ShmemFragmentStore
var db = new DatabaseImpl(store, config);

db.createNamespace("home");
db.createTable("home", "calendar");
db.createColumn("home", "calendar", "startDate");

// Write 1,000,000 rows (4 bytes each) — auto-splits into fragments of rowsPerFragment
byte[] allDates = new byte[1_000_000 * 4];
db.columnDataManager().writeColumn("home", "calendar", "startDate", allDates, 4);

// Snapshot
db.createSnapshot("backup-2024");

// Scan
DbScanResult scan = db.scanner().scan();

// Clean up
db.dropDatabase();
```

## Fragment Splitting

`ColumnDataManager.writeColumn` splits data by `rowSizeBytes × rowsPerFragment`:
- Input: `allRows` (N rows × rowSizeBytes bytes)
- Output: ⌈N / rowsPerFragment⌉ fragment files, each up to `rowsPerFragment × rowSizeBytes` bytes
