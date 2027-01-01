# sql (mdb-sql) — SQL Engine Bridge

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![License MIT](https://img.shields.io/badge/license-MIT-green)

A pure Java bridge exposing row-oriented SQL semantics over MDB's column-store.
It is not a SQL parser — it provides typed CRUD APIs (`RowStore`,
`SchemaView`/`SchemaEditor`, `SqlTypeRegistry`, `StreamIngester`) that a SQL
engine (PEX-SQL) or other row-oriented client calls. No new persistence formats,
no IPC — everything delegates to `FragmentStore`.

For per-sub-module test counts see the README badges of [`api`](api/README.md),
[`core`](core/README.md), and [`server`](server/README.md).

## Sub-modules

| Module | Artifact | Description |
|--------|----------|-------------|
| `sql/api` | `ssg:mdb-sql-api` | Contracts: `RowStore`, `SchemaView/Editor`, `SqlTypeRegistry`, `StreamIngester` |
| `sql/core` | `ssg:mdb-sql-core` | Implementations: `ColumnStoreRowStore`, schema view/editor, type registry, buffered ingest |
| `sql/server` | `ssg:mdb-sql-server` | Server-side utilities: `SchemaChangePublisher`, `RowIdEncoder` |

## Quick Start

```java
// Row-oriented CRUD over the column store
var rowStore = new ColumnStoreRowStore(store, tableDescriptorStore, config);
long rowId = rowStore.insertRow("_live", "demo", "contacts", new Object[]{42L, "Alice"});
Object[] row = rowStore.readRow("_live", "demo", "contacts", rowId);
```

For the full design (row ID convention, data flows, DECIMAL encoding, type
mapping) see [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md); requirements and
design decisions in [doc/REQUIREMENTS.md](doc/REQUIREMENTS.md).
