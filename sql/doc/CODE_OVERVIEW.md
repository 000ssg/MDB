# sql — Code Overview

See also: [Top-level overview](../docs/CODE_OVERVIEW.md)

## Purpose

The `sql/` subtree is a SQL bridge layer that maps row-oriented operations onto MDB's columnar
fragment model. It does not implement a SQL parser; instead it provides typed CRUD APIs
(`RowStore`, `SchemaEditor/View`, `StreamIngester`) that a SQL engine or other row-oriented
client can call.

## Sub-modules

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
| `DecimalEncoder` | Fixed-point encoding for `DECIMAL` columns: scaled long stored as INT with scale annotation |

### sql/server (server-side utilities)

| Type | Role |
|------|------|
| `RowIdEncoder` | Encode/decode `rowId ↔ (fragmentId, rowIndex, rowBits)`; bit layout: high bits = fragmentId, low `rowBits` bits = rowIndex |
| `SchemaChangePublisher` | Wraps `SchemaEditor`; fires change events to registered `SchemaChangeListener`s |
| `SchemaChangeListener` | Interface for schema change event subscribers |

## Row ID Encoding

`RowIdEncoder` packs a `(fragmentId, rowIndex)` pair into a single `long`:
- MSB: 1 bit always 0 (non-negative rowId)
- Next `(63 - rowBits)` bits: fragmentId
- Low `rowBits` bits: rowIndex (default rowBits = 16 for up to 65535 rows per fragment)

Row IDs are stable within a snapshot as long as no vacuum (renumbering) has been run.

## DECIMAL Encoding

`DECIMAL` values are stored as scaled longs. For `DECIMAL(10, 2)`, the value `123.45` is stored
as `12345` (scale 2). The scale is embedded in the column descriptor, not in the fragment data.
This ensures deterministic ordering for range queries without floating-point drift.

## Tests

- `ColumnStoreRowStoreTest` (sql/core) — 7 tests: insert/scan, readRow, update, delete, DECIMAL round-trip, multiple rows order, nonexistent row
- `DecimalEncoderTest` (sql/core) — 8 tests: encode/decode, scale, overflow detection
- `DefaultSqlTypeRegistryTest` (sql/core) — 15 tests: all SQL type mappings, unknown type
- `RowIdEncoderTest` (sql/server) — 6 tests: encode/decode, row bits, fragment ID extraction

## Ambiguity: Row IDs After Vacuum

After a vacuum operation, fragment IDs are renumbered. Any cached row IDs become stale.
There is currently no invalidation mechanism for externally cached row IDs.

**Proposal**: expose a `VacuumResult` containing a remapping of old → new fragment IDs so
callers can update cached row IDs, or document that all cached row IDs must be discarded after vacuum.
