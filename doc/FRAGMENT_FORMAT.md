# Fragment File Format

This document describes the binary format of column fragment files (`.frag` / `.sfrag`) in MDB.

## Column-oriented storage overview

MDB stores data in a **column-oriented** layout. Each table has one directory per column, and
each column directory contains numbered fragment files.  A logical "row" at position `rowIndex`
in fragment `fragmentId` is reconstructed by reading the entry at `rowIndex` from each column's
fragment file for the same `fragmentId`.

```
basePath/
  _live/
    <namespace>/
      <table>/
        _schema.json          ← TableDescriptor (column types, constraints, defaults)
        <column>/
          1.frag              ← fragment 1 column data
          2.sfrag             ← fragment 2 column data (structured, includes min/max header)
          ...
```

## Entry layout

Each fragment file is a flat array of fixed-size entries (for fixed-type columns) or a
length-prefixed array (for TEXT / BYTE_ARRAY columns).

### Fixed-type columns (BOOLEAN, BYTE, CHAR, INT, LONG, DOUBLE, REFERENCE)

```
[ flag : 1 byte ][ value : N bytes ]
```

For indexed columns a 2-byte LE rank prefix is inserted after the flag:

```
[ flag : 1 byte ][ rank_lo : 1 byte ][ rank_hi : 1 byte ][ value : N bytes ]
```

Value sizes:

| Type      | Bytes |
|-----------|-------|
| BOOLEAN   | 1     |
| BYTE      | 1     |
| CHAR      | 2     |
| INT       | 4     |
| LONG      | 8     |
| DOUBLE    | 8     |
| REFERENCE | 8     |

### Variable-type columns (TEXT, BYTE_ARRAY)

```
[ n : int32 LE ][ offsets : n × int32 LE ][ entries... ]
```

Each entry:

```
[ flag : 1 byte ][ length : int32 LE ][ bytes : length bytes ]
```

(For indexed variable columns, 2 rank bytes are inserted between the flag and the length.)

## Flag byte encoding

Each entry begins with a 1-byte flag:

```
 7       3   2   1   0
┌───────┬───┬───┬───┬───┐
│  mod  │ r │ r │ r │vs │  (bit layout)
└───────┴───┴───┴───┴───┘
```

| Bits | Name           | Meaning |
|------|----------------|---------|
| 7    | modified       | 1 = entry was written/modified in the current transaction |
| 6–3  | reserved       | always 0 |
| 2–0  | value_state    | see table below |

### value_state enum

| value_state | Java constant       | C++ constant    | Meaning |
|-------------|---------------------|-----------------|---------|
| 0           | `FLAG_NO_VALUE`     | `FLAG_NO_VALUE` | No value present; data bytes are zeroed |
| 1           | `FLAG_NULL`         | `FLAG_NULL`     | Explicitly null; data bytes are zeroed |
| 2           | `FLAG_DEFAULT`      | `FLAG_DEFAULT`  | Use column's `defaultValue` from schema |
| 3           | `FLAG_HAS_VALUE`    | `FLAG_HAS_VALUE`| Actual value is stored in data bytes |

### Zeroing rule

- **Init / write**: when writing an entry with state NO_VALUE, NULL, or DEFAULT, the data bytes
  must be filled with `0x00`.
- **Commit merge**: before copying entries to the target snapshot, zero the data bytes of any
  entry whose state is NO_VALUE or NULL.
- **Read**: always check the flag before returning data. If `valueState(flag) == NO_VALUE` or
  `valueState(flag) == NULL`, return a zero-filled array (or `null`). Never return stale bytes
  that may be left on disk from a previous write.

### DEFAULT semantics

When `valueState(flag) == DEFAULT`:
- The entry's data bytes are zeroed (they carry no information).
- The reader should return `ColumnDescriptor.defaultValue` from the table schema.
- If `defaultValue` is null/empty, DEFAULT behaves like NULL.
- On commit, DEFAULT state is preserved in the target fragment (it is a schema-level signal).

## Structured fragment format (.sfrag)

A `.sfrag` file wraps the column data payload in a header containing min/max statistics and
per-row flags.  The Java class is `StructuredPayload`; the C++ reader/writer is in
`structured_fragment_test.cpp`.

```
[ magic     : uint64 LE  ]   0x4642445F42444D53
[ headerSize: uint32 LE  ]   size of the header section (bytes after this field)
[ minSize   : uint32 LE  ]   length of min-value bytes
[ minValue  : minSize bytes ]
[ maxSize   : uint32 LE  ]
[ maxValue  : maxSize bytes ]
[ countAll      : int64 LE ]
[ countInserted : int64 LE ]
[ countModified : int64 LE ]
[ countDeleted  : int64 LE ]
[ countUpserted : int64 LE ]
[ state     : uint8       ]  0=NEW, 1=PARTIAL, 2=DELETED
[ lastChangeMs : int64 LE ]
[ rowFlagsSize : uint32 LE ]
[ rowFlags  : rowFlagsSize bytes ]  ceil(countAll / 2) bytes; 4 bits per row
--- payload (column data entries as described above) ---
```

### StructuredFragmentMeta row-flags nibble encoding

Each row gets a 4-bit nibble packed 2 per byte (low nibble = even row, high nibble = odd row).

Nibble layout:

| Bit | Name     | Meaning |
|-----|----------|---------|
| 3   | modified | row was modified in this transaction |
| 2–0 | state    | same value_state enum as per-entry flag |

Java helpers in `StructuredFragmentMeta`:
- `valueState(nibble)` — extract bits 2–0
- `isModified(nibble)` — check bit 3
- `makeNibble(state, modified)` — compose
- `setRowFlag(flags, rowIndex, nibble)` — write nibble into byte array
- `rowFlag(rowIndex)` — read nibble

## Java constants

`ColumnValueCodec` (mdb-core):

```java
FLAG_NO_VALUE  = 0      // 0x00
FLAG_NULL      = 1      // 0x01
FLAG_DEFAULT   = 2      // 0x02
FLAG_HAS_VALUE = 3      // 0x03
MODIFIED_BIT   = 0x80   // bit 7

valueState(flag)               // bits 2-0
isModified(flag)               // bit 7
makeFlag(state, modified)      // compose
```

## `nextRowIndex` field

The `nextRowIndex` field was added at the end of the `.sfrag` header (after `rowFlags`) to
support tracking how full a fragment is.

| Value | Meaning |
|-------|---------|
| `0`   | Fresh/empty fragment — no rows written yet |
| `-1`  | Full fragment — all row slots used; cannot append more rows |
| `N > 0` | Next available row slot index |

Binary encoding: LE int64 appended after `row_flags`.  Old readers that do not cover this
field in the header will default to `0`.  `header_size` is self-describing so backward
compatibility is preserved.

---

## Partial fragments (`.pfrag`)

A partial fragment encodes only a **subset** of rows from a full fragment, together with an
uncompressed integer index mapping each partial position to its row index in the full fragment.
Partial fragments are **transient** — they are never stored permanently on disk; `FileFragmentStore.save()`
merges them into the corresponding full `.sfrag` at write time.

### When partial fragments are used

If `modifiedRows / totalRows < 0.25` (`PartialFragmentDecider.PARTIAL_THRESHOLD`), a partial
fragment is preferred over a full one (smaller wire payload, fits in a UDP datagram more easily).
`DeltaPushProtocol.writeDelta(..., usePartialOptimization=true)` applies this automatically.

### Binary layout

```
[8]  PFRAG_MAGIC      (LE int64 = 0x47415246_50424D4CL)
[4]  header_size      (LE int32 — bytes after byte-12 up to data)
[8]  full_row_count   (LE int64 — total rows in the corresponding FULL fragment)
[8]  partial_count    (LE int64 — number of rows in this partial fragment)
[4]  state            (LE int32: 0=NEW, 1=PARTIAL, 2=DELETED)
[8]  last_change_ms   (LE int64)
[4]  row_index_size   (LE int32 — must equal partial_count × 4)
[row_index_size bytes] row_index  (LE int32[], uncompressed; row_index[i] = full row index for partial entry i)
[4]  row_flags_size   (LE int32 — ceil(partial_count/2) bytes)
[row_flags_size bytes] row_flags  (same nibble format as sfrag, but for partial rows only)
--- data at byte 12 + header_size ---
[...] column-data entries for ONLY the partial_count rows (same ColumnValueCodec format)
```

### Merging partial into full

Algorithm in `FileFragmentStore.mergePartialIntoFull()`:

1. Load existing full `.sfrag` (or synthesise an empty one if none exists).
2. Infer entry size from `fullData.length / fullRowCount`.
3. For each `i` in `[0..partial_count)`:
   - copy `partialData[i*entrySize .. (i+1)*entrySize]`
   → `fullData[rowIndex[i]*entrySize ..]`
4. Write merged result as new `.sfrag`.
5. Partial `.pfrag` bytes are never written to disk.

For variable-length columns the merge falls back to treating the partial data as a full
replacement (the fixed-size assumption cannot be applied).

---

## C++ constants

`fragment_flags.h` (native/include):

```cpp
FLAG_NO_VALUE  = 0
FLAG_NULL      = 1
FLAG_DEFAULT   = 2
FLAG_HAS_VALUE = 3
MODIFIED_BIT   = 0x80

valueState(flag)           // bits 2-0
isModified(flag)           // bit 7
makeFlag(state, modified)  // compose
isAbsent(flag)             // true if NO_VALUE or NULL
```
