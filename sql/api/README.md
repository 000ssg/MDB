# sql/api — SQL Engine Bridge Contracts

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 0](https://img.shields.io/badge/tests-0-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Zero-implementation module defining all public contracts for the SQL engine bridge.
Depends only on `mdb-api`. Provides row-oriented abstractions over MDB's column-store internals.

## Interfaces

| Interface | Description |
|-----------|-------------|
| `RowStore` | Row-oriented CRUD over MDB columns: `scanRows`, `readRow`, `insertRow`, `updateRow`, `deleteRow`, `findRows` |
| `SchemaView` | Read namespace/table/column metadata from MDB descriptors |
| `SchemaEditor` | DDL: createTable, addColumn, dropColumn, renameColumn, dropTable |
| `SqlTypeRegistry` | Map SQL DDL type strings ↔ `ColumnDescriptor`; e.g. `DECIMAL(10,2)` → type=DECIMAL, scale=2, precision=10 |
| `StreamIngester` | Append-only buffered ingest: `ingest(ns, table, tsMs, values[])`; auto-flushes at `rowsPerFragment` |

## Value Types

| Type | Description |
|------|-------------|
| `RowScanResult` | Record: `long[] rowIds` + `List<Object[]> rows`; parallel arrays — `rowIds[i]` corresponds to `rows.get(i)` |

## Row ID Convention

Row IDs are opaque `long` values from the SQL layer's perspective. Internally MDB decomposes them into `(fragmentId, rowIndex)` using the same bit-split as the REFERENCE type:

```
rowId = (fragmentId << rowBits) | rowIndex
```

`rowBits` is taken from the first `unique=true` column's `ColumnDescriptor.rowBits()`, defaulting to 32.
Use `RowIdEncoder` (in `sql/server`) to encode/decode.

## SQL Type Mapping

| SQL Type | MDB ColumnType | Notes |
|----------|----------------|-------|
| `INTEGER` / `INT` | `INT` | |
| `TINYINT` | `BYTE` | |
| `SMALLINT` | `INT` | |
| `BIGINT` | `LONG` | |
| `FLOAT` / `REAL` | `DOUBLE` | |
| `DOUBLE PRECISION` / `DOUBLE` | `DOUBLE` | |
| `DECIMAL(p,s)` / `NUMERIC(p,s)` | `DECIMAL` | scale=s, precision=p; comparable BE encoding |
| `VARCHAR(n)` / `CHAR(n)` | `TEXT` | maxLength=n |
| `TEXT` | `TEXT` | |
| `BOOLEAN` / `BOOL` | `BOOLEAN` | |
| `DATE` | `LONG` | epoch days; SQL layer converts |
| `TIME` | `LONG` | epoch ms of day; SQL layer converts |
| `TIMESTAMP` | `LONG` | epoch ms; SQL layer converts |
| `BLOB` / `BINARY` / `VARBINARY` | `BYTE_ARRAY` | |

## Documentation

| Document | Description |
|----------|-------------|
| [MDB_EXTENSION.md](../doc/MDB_EXTENSION.md) | Original extension plan |
| [ARCHITECTURE.md](../doc/ARCHITECTURE.md) | Architecture diagrams and data flows |
| [REQUIREMENTS.md](../doc/REQUIREMENTS.md) | Requirements and design decisions |
