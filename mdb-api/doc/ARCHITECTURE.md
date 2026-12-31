# mdb-api Architecture

## Purpose
Zero-dependency contract module. Defines the `FragmentStore` and `CompressionCodec` interfaces
that all other modules depend on, plus value types and configuration.

## Key Design Decisions

- `FragmentId` is a record with a compact `toPath()` for file naming.
- `Fragment` carries a `compressed` flag so higher layers can distinguish raw from compressed payloads.
- `MdbConfig` uses the record `with*` pattern for immutable reconfiguration.
- All exceptions extend `MdbException` for uniform catch handling.

## Validation Rules

| Type | Kind | Role |
|------|------|------|
| `FragmentStore` | interface | Persistence abstraction: save/load/delete/exists/search/vacuum/drop |
| `CompressionCodec` | interface | Compress/decompress byte arrays with a size-prefix wire format |
| `DatabaseStructure` | interface | Read-only schema view: namespaces, tables, columns, snapshots |
| `TableDescriptorStore` | interface | Load/save `TableDescriptor` (typed schema) per snapshot |
| `SnapshotFlushable` | interface | Extension for stores that buffer writes: flush a snapshot before commit |
| `Fragment` | record | Data + optional `StructuredFragmentMeta`; factory methods `uncompressed()` / `structured()` |
| `FragmentId` | record | `(snapshot, namespace, table, column, fragmentId)` → file path via `toPath()` |
| `MdbConfig` | record | Immutable configuration with fluent `withX()` builders |
| `StructuredFragmentMeta` | record | Range metadata (min/max/counts/row flags) for range-pruning search |
| `ByteSlice` | class | Zero-copy byte-array window: sequential read/write of primitives in BE and LE |
| `NoValue` | singleton | Sentinel meaning "field not supplied" (distinct from Java null = "store NULL") |
| `VacuumRequest` | record | Typed vacuum request (TABLE / TABLES / NAMESPACE / DB scope) |
| `DropRequest` | record | Drop (truncate or schema+data) a table |
| `TemporaryNamespace` | class | `NAME = "_temp"` constant + `isTemporary(String)` predicate |

## Nibble Flag Layout (StructuredFragmentMeta row flags)

`FragmentId` validates: snapshot non-null, namespace/table/column non-blank, fragmentId ≥ 0.
`MdbConfig` validates: rowsPerFragment > 0, shmemName non-blank, arenaSize > 0, commandSlots > 0, baseDirectory non-blank.

## Tests

Each row occupies one nibble (4 bits) in the `rowFlags` byte array:
- Bits 2-0: value state — 0=NO_VALUE, 1=NULL, 2=DEFAULT, 3=HAS_VALUE
- Bit 3 (0x08): MODIFIED_BIT — set when the row was modified in this transaction

The deprecated constants `FLAG_NULL_VALUE`, `FLAG_NOT_CHANGED`, and `FLAG_MODIFIED` map to the
new layout but should be avoided in new code.

## Test Suites

Tests are in `src/test/java/ssg/mdb/api/`:
- `FragmentIdTest` — path construction, validation
- `MdbConfigTest` — builder defaults, validation exceptions
- `StructuredFragmentMetaTest` — nibble flag accessors, row flag round-trip
- `ByteSliceTest` — all read/write operations, slice, reset, ByteBuffer.of()
- `ApiValueTypesTest` — NoValue, Fragment, DropRequest, VacuumRequest
