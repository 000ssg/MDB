# mdb-api — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Zero-dependency contract layer: every public interface, value type, enum, and
exception of MDB. Other modules and external consumers depend on it without
pulling in any logic or native code.

## Key Types

| Type | Kind | Role |
|------|------|------|
| `FragmentStore` | interface | Persistence abstraction: save/load/delete/exists/search/vacuum/drop |
| `CompressionCodec` | interface | Compress/decompress with a size-prefix wire format |
| `TableDescriptorStore` | interface | Load/save typed `TableDescriptor` per snapshot |
| `Fragment` / `FragmentId` | records | Data payload + `(snapshot, ns, table, col, id)` addressing |
| `MdbConfig` | record | Immutable config, `withX()` builders |
| `StructuredFragmentMeta` | record | Range metadata (min/max/counts/row flags) |
| `ColumnValueEncoder` | class | Comparable value encoding for all column types incl. DECIMAL |
| `ByteSlice` | class | Zero-copy byte-array window (BE/LE primitives) |
| `NoValue` | singleton | "field not supplied" — distinct from Java null = "store NULL" |
| `TemporaryNamespace` | class | `_temp` constant + predicate |

## Module Invariants

- No module-level runtime dependencies — never add one.
- No logic: interfaces, records, enums, exceptions, and the value encoder only.
- `FragmentId` validation: snapshot non-null, ns/table/column non-blank, fragmentId ≥ 0.
- All exceptions extend `MdbException`.
- `ColumnValueEncoder`'s comparable encodings must preserve natural type order
  under `Arrays.compareUnsigned` (the DECIMAL 3-segment layout is the reference).
