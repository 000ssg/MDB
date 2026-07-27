# MDB Extension Plan — SQL Support Foundations

> **Status:** Implemented in Session 17 (commit `c0ad3e6`). All items from this plan are complete.
> See [ARCHITECTURE.md](ARCHITECTURE.md) for the as-built design and [REQUIREMENTS.md](REQUIREMENTS.md) for rationale.

## Goal

Add a SQL engine bridge module enabling MDB to serve as the storage backend for a SQL execution
engine (PEX-SQL). All changes must be additive — no breaking changes to existing `mdb-*` modules.

## Modules

| Module | Artifact | Role |
|--------|----------|------|
| `sql/api` | `ssg:sql-api` | Zero-implementation contracts; depends only on `mdb-api` |
| `sql/core` | `ssg:sql-core` | Implements all `sql/api` interfaces; depends on `mdb-core` |
| `sql/server` | `ssg:sql-server` | Server-side utilities; depends on `mdb-server-java` + `sql/core` |

## Planned Interfaces (`sql/api`)

| Interface | Description |
|-----------|-------------|
| `RowStore` | Row-oriented CRUD: `insertRow`, `readRow`, `updateRow`, `deleteRow`, `scanRows`, `findRows` |
| `SchemaView` | Read namespaces/tables/columns from `TableDescriptorStore` |
| `SchemaEditor` | DDL: `createTable`, `addColumn`, `dropColumn`, `renameColumn`, `dropTable` |
| `SqlTypeRegistry` | SQL DDL type string ↔ `ColumnDescriptor` mapping |
| `StreamIngester` | Append-only buffered ingest with auto-flush |

## Row ID Design

The SQL layer uses a single opaque `long rowId`. MDB decomposes it internally:

```
rowId = (fragmentId << rowBits) | rowIndex
```

- `rowBits` comes from the first `unique=true` column's `ColumnDescriptor.rowBits()`, defaulting to 32.
- This reuses the same bit-split as MDB's existing REFERENCE type encoding.
- `RowIdEncoder` (in `sql/server`) is the canonical encode/decode utility.

## DECIMAL Encoding

DECIMAL values use a 3-part comparable byte encoding:

| Segment | Size | Value |
|---------|------|-------|
| Sign byte | 1 | `0x00`=negative, `0x80`=zero, `0xFF`=positive |
| Comparable scale | 4 BE | `scale XOR 0x80000000` |
| Magnitude | variable | `unscaled.toByteArray()`; bitwise-complemented for negatives |

`Arrays.compareUnsigned` on encoded bytes yields the same order as `BigDecimal.compareTo`.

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

## Schema Management

- `MdbSchemaView` — reads namespace/table metadata by walking `basePath/<snapshot>/` dirs (skips `_`-prefixed dirs)
- `MdbSchemaEditor` — writes via `TableDescriptorStore` (JSON files: `_schema.json`) + `FragmentStore.drop()`
- `SchemaChangePublisher` — wraps `MdbSchemaEditor` (decorator); fires events to registered `SchemaChangeListener` instances after each DDL operation

## Stream Ingest (`BufferingStreamIngester`)

- Per-table `ReentrantLock` for thread safety
- Buffers rows in memory; auto-flushes when buffer reaches `rowsPerFragment`
- Prepends `_ts LONG` column (epoch ms) to every table — first column by convention
- `flush()` force-writes a partial fragment

## Module Dependency Rationale

```
sql/server → sql/core → sql/api → mdb-api
sql/server → mdb-server-java
sql/core   → mdb-core → mdb-api
```

- `sql/api`: zero-dependency contracts; SQL engine depends only on interfaces
- `sql/core`: lightweight; no server-side dependencies
- `sql/server`: depends on `mdb-server-java`; server-side only

## Constraints

- No changes to `mdb-api`, `mdb-core`, or any other existing module (additive only)
- Exception: add `DECIMAL` to `ColumnType` enum; add `scale`, `precision`, `sqlTypeName` fields to `ColumnDescriptor`
- No new persistence format
- No new IPC mechanism — delegate entirely to `FragmentStore`
