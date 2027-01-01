# sql/core — SQL Engine Bridge Implementation

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 30](https://img.shields.io/badge/tests-30-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Implements the `sql/api` interfaces using MDB's `FragmentStore`, `TableDescriptorStore`,
and `ColumnValueEncoder`. Handles DECIMAL encoding, row-ID decomposition, schema enumeration,
and buffered stream ingest.

## Key Classes

| Class | Description |
|-------|-------------|
| `ColumnStoreRowStore` | Implements `RowStore`; maps row IDs ↔ (fragmentId, rowIndex); delegates to `FragmentStore` for storage and `ColumnValueEncoder` for type-safe encode/decode |
| `MdbSchemaView` | Implements `SchemaView`; lists namespaces/tables by walking `basePath/snapshot/` dirs; loads `ColumnDescriptor` list from `TableDescriptorStore` |
| `MdbSchemaEditor` | Implements `SchemaEditor`; creates/drops tables by calling `TableDescriptorStore` and `FragmentStore.drop()` |
| `DefaultSqlTypeRegistry` | Implements `SqlTypeRegistry`; static mapping of all standard SQL type names; preserves `sqlTypeName` for round-trip |
| `BufferingStreamIngester` | Implements `StreamIngester`; per-table `ReentrantLock`; auto-flushes at `rowsPerFragment`; prepends `_ts` LONG column for event timestamps |

## Usage

```java
FragmentStore store = new DirectMdbServer(Path.of("/data/mdb"));
TableDescriptorStore descriptors = store.tableDescriptorStore();
Path basePath = Path.of("/data/mdb");

// Row CRUD
RowStore rows = new ColumnStoreRowStore(store, descriptors);

long rowId = rows.insertRow("live", "crm", "contacts",
    new Object[]{"Alice", "alice@example.com", 42});

Object[] row = rows.readRow("live", "crm", "contacts", rowId);

rows.updateRow("live", "crm", "contacts", rowId,
    new Object[]{null, "newalice@example.com", null}); // only email updated

rows.deleteRow("live", "crm", "contacts", rowId);

// Schema
SchemaView schema = new MdbSchemaView(descriptors, basePath);
List<String> ns = schema.namespaces("live");
List<ColumnDescriptor> cols = schema.columns("live", "crm", "contacts");

// Type registry
SqlTypeRegistry types = new DefaultSqlTypeRegistry();
ColumnDescriptor.Builder dec = types.fromSqlType("DECIMAL", 10, 2);
String sqlName = types.toSqlTypeName(dec.build()); // "DECIMAL(10,2)"

// Stream ingest
StreamIngester ingester = new BufferingStreamIngester(store, descriptors, 65535);
ingester.ingest("live", "events", System.currentTimeMillis(), new Object[]{"click", "homepage"});
ingester.flush("live", "events");
```

## DECIMAL Encoding

DECIMAL values use a 3-part comparable byte encoding that ensures correct sort order across all values:

1. **Sign byte** (1 byte): `0x00` = negative, `0x80` = zero, `0xFF` = positive
2. **Comparable scale** (4 bytes BE): `scale XOR 0x80000000`
3. **Magnitude** (variable): `BigDecimal.unscaledValue().toByteArray()`, bitwise-complemented for negative values

`Arrays.compareUnsigned` on the encoded bytes produces the same order as natural `BigDecimal.compareTo`.

## Fragment Binary Format

`ColumnStoreRowStore` uses a per-column fragment layout:

```
[rowCount(4 BE)] [deleted_bits: ceil(rowCount/8) bytes]
  [entry0_len(4 BE)] [entry0 value bytes]
  ...
```

- `deleted_bits`: bit `i` of byte `(i/8)` is set if row `i` is deleted
- `entry_len = 0` means null value
- The entire fragment is rewritten on each update (optimised for small tables and stream ingest)

## Documentation

| Document | Description |
|----------|-------------|
| [MDB_EXTENSION.md](../doc/MDB_EXTENSION.md) | Original extension plan |
| [ARCHITECTURE.md](../doc/ARCHITECTURE.md) | Architecture diagrams and data flows |
| [REQUIREMENTS.md](../doc/REQUIREMENTS.md) | Requirements and design decisions |
