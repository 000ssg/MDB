# mdb-api — Core Interfaces and Value Types

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 49](https://img.shields.io/badge/tests-49-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Zero-dependency module defining all public contracts for the MDB system.

> See [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) for component rationale and design decisions.
No implementation code — only interfaces, records, enums, and exceptions.

## Interfaces

| Interface | Description |
|-----------|-------------|
| `FragmentStore` | Persistence abstraction: `save`, `load`, `delete`, `exists`, `searchFragments` |
| `CompressionCodec` | `compress(byte[])`, `decompress(byte[], int originalSize)` |
| `DatabaseStructure` | Read-only schema view: namespaces, tables, columns, fragment counts |

## Value Types

| Type | Description |
|------|-------------|
| `FragmentId` | Record: snapshot, namespace, table, column, `fragmentId` (int64); generates file path via `toPath()` |
| `Fragment` | Record: FragmentId + byte[] data + StructuredFragmentMeta meta; factory methods `uncompressed`, `structured`; `isStructured()` |
| `StructuredFragmentMeta` | Record: minValue, maxValue, count fields (5×long), state, lastChangeMs, rowFlags; inner enum `FragmentState`; row flag constants and `rowFlag(int)` accessor |
| `FragmentSearchRequest` | Record: snapshot, namespace, table, columns, op, value1, value2 |
| `MdbConfig` | Record: rowsPerFragment, compressionMode, algorithm, integrationMode, shmemName, arenaSize, commandSlots, baseDirectory |

## Enums

| Enum | Values |
|------|--------|
| `CompressionMode` | `SERVER_SIDE`, `CLIENT_SIDE` |
| `IntegrationMode` | `JNI`, `SHARED_MEMORY_IPC` |
| `CompressionAlgorithm` | `LZ4`, `SNAPPY`, `ZSTD` |
| `FragmentSearchOp` | `BELOW`, `BELOW_OR_EQUAL`, `CONTAINING`, `IN_RANGE`, `ABOVE_OR_EQUAL`, `ABOVE`, `OUT_OF_RANGE` |

## Utilities

| Class | Description |
|-------|-------------|
| `StructuredPayload` | Encode/decode structured wire format; magic `0x4642445F42444D53` ("SMDB\_FBD"); `split()`/`SplitView.reassemble()` for structured-aware compression |
| `StructuredFragmentValidator` | `validateForCommit(meta)` — throws `MdbException` if any row has `FLAG_MODIFIED` or any insert/modify/upsert count is non-zero |

## File Path Convention

`FragmentId.toPath()` returns: `<snapshot>/<namespace>/<table>/<column>/<fragmentId>`

Structured fragments are stored with the `.sfrag` extension; plain fragments use `.frag`.
Live data (empty snapshot) uses `_live` as the snapshot directory component.

## Type System

### ColumnType

| Value | Description |
|-------|-------------|
| `TEXT` | UTF-8 string |
| `BYTE` | 8-bit signed integer |
| `CHAR` | Single UTF-16 code unit (2 bytes) |
| `INT` | 32-bit signed integer |
| `LONG` | 64-bit signed integer |
| `DOUBLE` | 64-bit IEEE 754 double |
| `BOOLEAN` | Boolean (1 byte storage) |
| `REFERENCE` | 64-bit encoded reference: upper bits = fragment ID, lower bits = row index |
| `BYTE_ARRAY` | Opaque byte array |

### ColumnDescriptor

Describes a column's type and constraints. Created via `ColumnDescriptor.builder(name, type)`:

- `nullable` (default `true`) — whether null values are allowed
- `defaultValue` — default value (must be compatible with type)
- `maxLength` — max character count (TEXT only)
- `pattern` — regex validation pattern (TEXT only)
- `minValue` / `maxValue` — inclusive range (BYTE, INT, LONG, DOUBLE)
- `referencedNamespace` / `referencedTable` — target table for REFERENCE columns
- `rowBits` — bits allocated to row index in reference encoding (default 32, range 1-62)
- `maxBytes` — max byte count (BYTE_ARRAY only)

#### Reference encoding

A REFERENCE value is a 63-bit integer (MSB always 0):

```
[fragmentBits bits: fragment ID][rowBits bits: row index]
```

Where `fragmentBits = 63 - rowBits`. Reference 0 is always invalid. Methods:
- `encodeReference(fragmentId, rowIndex)` — encode, returns 0 on error
- `decodeFragmentId(ref)` / `decodeRowIndex(ref)` — decode
- `isValidReference(ref)` — validate (not 0, MSB clear, fragment >= 1)

### TableDescriptor

Schema of one table: `namespace`, `table`, `List<ColumnDescriptor>`.
- `column(name)` — look up by name
- `columnNames()` — ordered list of column names

Stored as JSON at `<basePath>/<snapshot>/<namespace>/<table>/_schema.json`.

### TableDescriptorStore

Interface for loading and saving `TableDescriptor` objects. Resolution: requested snapshot → `_live` fallback → null (untyped).

### ColumnValueEncoder

Comparable binary encoding used in `StructuredFragmentMeta.minValue`/`maxValue`:

| Type | Encoding |
|------|----------|
| BOOLEAN | 1 byte: 0x00=false, 0x01=true |
| BYTE | 1 byte two's complement |
| CHAR | 2 bytes BE unsigned |
| INT | 4 bytes BE, XOR 0x80000000 |
| LONG / REFERENCE | 8 bytes BE, XOR 0x8000000000000000 |
| DOUBLE | 8 bytes IEEE 754 with sign-aware bit manipulation |
| TEXT | UTF-8 bytes |
| BYTE_ARRAY | Raw bytes |

`Arrays.compareUnsigned` on encoded bytes gives the same order as natural type order.

### ValidationReport and TypeValidationException

`ValidationReport` carries `passed` flag and list of `ValidationError` records (rowIndex, columnName, fragmentPath, message).

`TypeValidationException` extends `MdbException` and wraps a `ValidationReport`. Thrown on commit when validation fails.

## Zero-Copy Utilities

### ByteSlice

A lightweight sliding window over a region of a `byte[]`. Zero-copy — no new array is allocated.

```java
ByteSlice slice = new ByteSlice(buf, offset, length);
int v = slice.readIntBE();    // read and advance
slice.putLongBE(42L);         // write and advance
ByteSlice sub = slice.slice(8); // take 8-byte sub-slice
```

Convenience factory: `ByteSlice.of(ByteBuffer bb)` wraps a `ByteBuffer`'s backing array without copying.

Use `ByteSlice` in hot paths instead of `byte[]` copies for encode/decode operations.

**Note:** `ColumnValueEncoder.encodeInto(ByteSlice, ColumnType, Object)` and `decodeFrom(ByteSlice, ColumnType, int)` are the zero-allocation primaries. The convenience `encode(Object, ColumnType)` / `decode(byte[], ColumnType)` methods delegate to them (they still allocate a result array, but not an intermediate buffer).

### NoValue

`NoValue.INSTANCE` is a sentinel meaning "the client did not supply a value for this column". It is distinct from `null` (which means "explicitly store a null").

| Value | Meaning | Row flag |
|-------|---------|----------|
| `NoValue.INSTANCE` | Client did not provide a value | `FLAG_NO_VALUE (0)` |
| `null` | Client explicitly stores null | `FLAG_NULL_VALUE (1)` |
| typed object | Client provides a value | `FLAG_NOT_CHANGED (2)` or `FLAG_MODIFIED (3)` |

`NoValue` is a **client-side concept only** — it is never serialized into fragment data. Passing `NoValue.INSTANCE` to `ColumnValueEncoder.encode()` throws `IllegalArgumentException`.

## Row Flag Encoding

4 bits per row, packed 2-per-byte: low nibble = even row index, high nibble = odd row index.

| Constant | Value | Meaning |
|----------|-------|---------|
| `FLAG_NO_VALUE` | 0 | No value / slot not used |
| `FLAG_NULL_VALUE` | 1 | Explicit null |
| `FLAG_NOT_CHANGED` | 2 | Row unchanged since last commit |
| `FLAG_MODIFIED` | 3 | Row modified — must not appear at commit time |
