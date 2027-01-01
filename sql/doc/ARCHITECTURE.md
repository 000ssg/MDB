# SQL Bridge — Architecture

## 1. Module Overview

The `sql/` module is a pure Java bridge that exposes row-oriented SQL semantics over MDB's
column-store. It adds no new persistence formats and introduces no IPC — it delegates entirely
to `FragmentStore`.

```mermaid
graph TD
    A[sql/server] --> B[sql/core]
    A --> C[mdb-server-java]
    B --> D[sql/api]
    B --> E[mdb-core]
    D --> F[mdb-api]
    E --> F
```

## 2. Row ID Convention

The SQL layer uses a single opaque `long rowId`. MDB decomposes it into `(fragmentId, rowIndex)`
using the same bit-split as the existing REFERENCE type encoding:

```
rowId = (fragmentId << rowBits) | rowIndex
```

- `rowBits` comes from the first `unique=true` column's `ColumnDescriptor.rowBits()`, defaulting to 32.
- This reuses the same bit-split as MDB's existing REFERENCE type encoding — no new convention.
- `RowIdEncoder` (in `sql/server`) is the canonical encode/decode utility.

## 3. RowStore Data Flow

```mermaid
sequenceDiagram
    participant SE as SQL Engine
    participant RS as RowStore
    participant CS as ColumnStoreRowStore
    participant CDM as ColumnDataManager
    participant FS as FragmentStore

    SE->>RS: insertRow(snap, ns, table, values[])
    RS->>CS: encode columns, compute rowId
    CS->>CDM: writeColumn per column
    CDM->>FS: save(Fragment)
    FS-->>CDM: ok
    CDM-->>CS: fragmentId, rowIndex
    CS-->>RS: rowId (encoded)
    RS-->>SE: long rowId

    SE->>RS: scanRows(snap, ns, table, predicate)
    RS->>CS: ColumnStoreRowStore.scanRows()
    CS->>FS: searchFragments(request)
    FS-->>CS: matching fragmentIds
    CS->>CS: decode rows, apply predicate
    CS-->>RS: RowScanResult
    RS-->>SE: RowScanResult
```

## 4. Schema Management

Schema operations use a two-layer design:

- **`MdbSchemaView`** reads namespace/table metadata by walking `basePath/<snapshot>/` dirs;
  skips `_`-prefixed dirs (reserved for internal use); loads column descriptors from `TableDescriptorStore`.
- **`MdbSchemaEditor`** writes via `TableDescriptorStore` (JSON files: `_schema.json`) and calls
  `FragmentStore.drop()` to remove column data on `dropColumn` / `dropTable`.
- **`SchemaChangePublisher`** wraps `MdbSchemaEditor` as a decorator and fires events to all
  registered `SchemaChangeListener` instances after each DDL operation. Listeners are optional;
  this keeps `MdbSchemaEditor` simple and testable in isolation.

## 5. Stream Ingest Path

`BufferingStreamIngester` provides append-only buffered ingest for event/stream tables:

- Per-table `ReentrantLock` for thread safety across concurrent producers.
- Rows buffered in memory; auto-flushed when buffer reaches `rowsPerFragment`.
- Prepends a `_ts LONG` column (epoch ms) to every table as the first column by convention —
  event time is always available for stream queries without application-managed timestamps.
- `flush()` force-writes a partial fragment at any time.

## 6. DECIMAL Encoding

DECIMAL values use a 3-part comparable byte encoding that ensures correct sort order across
all magnitudes and signs:

| Segment | Size | Value |
|---------|------|-------|
| Sign byte | 1 | `0x00`=negative, `0x80`=zero, `0xFF`=positive |
| Comparable scale | 4 BE | `scale XOR 0x80000000` |
| Magnitude | variable | `unscaled.toByteArray()`; bitwise-complemented for negatives |

`Arrays.compareUnsigned` on the encoded bytes yields the same total order as `BigDecimal.compareTo`.
This enables MDB's binary search on structured fragment min/max headers without deserializing
the full `BigDecimal`.

## 7. SQL Type Mapping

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

## 8. Sub-modules

### sql/api (contracts)

| Type | Role |
|------|------|
| `RowStore` | CRUD by `(snapshot, ns, table, rowId)`: insertRow, readRow, updateRow, deleteRow, scanRows |
| `RowScanResult` | Holds the list of decoded row arrays and their row IDs |
| `SchemaView` | Read-only metadata: listNamespaces, listTables, listColumns, getTableDescriptor |
| `SchemaEditor` | DDL: createTable, addColumn, dropColumn, renameColumn, dropTable |
| `SqlTypeRegistry` | SQL type string (e.g. `"INTEGER"`) → `ColumnDescriptor` mapping |
| `StreamIngester` | Append-only buffered ingest: `ingest(Object[])`, auto-flush on rowsPerFragment |

### sql/core (implementations)

| Type | Role |
|------|------|
| `ColumnStoreRowStore` | `RowStore` over `FragmentStore` + `TableDescriptorStore`; maps `rowId → (fragmentId, rowIndex)` |
| `MdbSchemaView` | `SchemaView` backed by a `TableDescriptorStore` + filesystem walk |
| `MdbSchemaEditor` | `SchemaEditor` that writes `TableDescriptor` JSON schemas |
| `DefaultSqlTypeRegistry` | Maps: INTEGER→INT, BIGINT→LONG, FLOAT→DOUBLE, DECIMAL(p,s)→DECIMAL, VARCHAR(n)→TEXT, BOOLEAN→BOOLEAN, BLOB→BYTE_ARRAY, TIMESTAMP→LONG, etc. |
| `BufferingStreamIngester` | Per-table lock; auto-flush at `rowsPerFragment`; prepends `_ts` (epoch ms) as first column |
| DECIMAL encoding | Via `ColumnValueEncoder` (mdb-api): 3-segment comparable encoding — see [§6 DECIMAL Encoding](#6-decimal-encoding) |

### sql/server (server-side utilities)

| Type | Role |
|------|------|
| `RowIdEncoder` | Encode/decode `rowId ↔ (fragmentId, rowIndex, rowBits)`; bit layout: high bits = fragmentId, low `rowBits` bits = rowIndex |
| `SchemaChangePublisher` | Wraps `SchemaEditor`; fires change events to registered `SchemaChangeListener`s |
| `SchemaChangeListener` | Interface for schema change event subscribers |

## 9. Test Suites

- `ColumnStoreRowStoreTest` (sql/core) — insert/scan, readRow, update, delete, DECIMAL round-trip, multiple rows order, nonexistent row
- `DecimalEncoderTest` (sql/core) — encode/decode, scale, overflow detection
- `DefaultSqlTypeRegistryTest` (sql/core) — all SQL type mappings, unknown type
- `RowIdEncoderTest` (sql/server) — encode/decode, row bits, fragment ID extraction
