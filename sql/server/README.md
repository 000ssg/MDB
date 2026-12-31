# sql/server — SQL Bridge Server Utilities

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 6](https://img.shields.io/badge/tests-6-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Server-side utilities for the SQL bridge: schema change notifications and row ID encoding.
Depends on `mdb-server-java` and `sql/core`.

## Key Classes

| Class | Description |
|-------|-------------|
| `SchemaChangePublisher` | Wraps `SchemaEditor`; fires `SchemaChangeListener` events after each DDL operation (create/drop table, add/drop column) |
| `SchemaChangeListener` | Interface: `onTableCreated`, `onTableDropped`, `onColumnAdded`, `onColumnDropped` |
| `RowIdEncoder` | Static utility: `encode(fragmentId, rowIndex, rowBits)`, `fragmentId(rowId, rowBits)`, `rowIndex(rowId, rowBits)` |

## Usage

```java
SchemaEditor editor = new MdbSchemaEditor(store.tableDescriptorStore(), store);

SchemaChangePublisher publisher = new SchemaChangePublisher(editor, List.of(
    new SchemaChangeListener() {
        public void onTableCreated(String snap, String ns, String table, TableDescriptor d) {
            System.out.println("Table created: " + d.table());
        }
        public void onTableDropped(String snap, String ns, String table) {}
        public void onColumnAdded(String snap, String ns, String table, ColumnDescriptor col) {}
        public void onColumnDropped(String snap, String ns, String table, String colName) {}
    }
));

publisher.createTable("live", "crm", "contacts", new TableDescriptor("crm", "contacts", columns));

// Row ID encoding
long rowId  = RowIdEncoder.encode(fragmentId, rowIndex, 32);
long fragId = RowIdEncoder.fragmentId(rowId, 32);
long rowIdx = RowIdEncoder.rowIndex(rowId, 32);
```

## Documentation

| Document | Description |
|----------|-------------|
| [MDB_EXTENSION.md](../doc/MDB_EXTENSION.md) | Original extension plan |
| [ARCHITECTURE.md](../doc/ARCHITECTURE.md) | Architecture diagrams and data flows |
| [REQUIREMENTS.md](../doc/REQUIREMENTS.md) | Requirements and design decisions |
