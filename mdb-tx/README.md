# mdb-tx — Transaction Manager

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 34](https://img.shields.io/badge/tests-34-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

Optimistic-concurrency transaction management with partial fragment composition and type validation for any `FragmentStore`.

> See [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) for component rationale and design decisions.

## Dependency

```xml
<dependency>
    <groupId>ssg</groupId>
    <artifactId>mdb-tx</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## Usage

```java
FragmentStore raw = new JniFragmentStore(config);
FragmentRegistry registry = new FragmentRegistry();
TransactionManagerImpl txManager = new TransactionManagerImpl(raw, registry);
TransactionalFragmentStore store = new TransactionalFragmentStore(raw);

// Begin a transaction
Transaction tx = txManager.begin("");   // "" = live data as base

// Wrap the store with this transaction
store.withTransaction(tx);

// Reads and writes are now snapshot-isolated
store.save(Fragment.uncompressed(id, data));
Fragment f = store.load(id);

// Clear transaction association before committing
store.withTransaction(null);

// Commit: merges tx snapshot into live, detects conflicts
try {
    txManager.commit(tx, "");
} catch (ConflictException e) {
    // Another transaction committed the same fragment between begin and commit
    System.err.println("Conflict on: " + e.conflictingFragment());
}

// Or rollback
txManager.rollback(tx);
```

## When to use transactions

- **Batch tx**: many saves in one transaction — best throughput (one conflict check per commit)
- **Per-op tx**: each save wrapped individually — maximum isolation, some overhead
- **No tx**: direct store usage — maximum performance, no isolation

## Nested transactions

```java
Transaction outer = txManager.begin("");
Transaction inner = txManager.beginNested(outer);
// ... write in inner ...
txManager.commit(inner, outer.txSnapshot()); // merges inner into outer's snapshot
// ... outer can now read inner's changes ...
txManager.commit(outer, ""); // merges outer (including inner's changes) into live
```

## Type Validation

When a `TableDescriptorStore` is wired in, `commit()` validates every structured fragment
that has a schema before merging files into the target snapshot.

```java
TransactionManagerImpl txManager = new TransactionManagerImpl(raw, registry);
txManager.setTableDescriptorStore(new FileTableDescriptorStore(basePath));
```

On failure a `TypeValidationException` (extending `MdbException`) is thrown. It carries a
`ValidationReport` with a list of `ValidationError` records:

| Field | Type | Meaning |
|-------|------|---------|
| `rowIndex` | long | Zero-based row in the fragment |
| `columnName` | String | Column where validation failed |
| `fragmentPath` | String | File path of the offending fragment |
| `message` | String | Human-readable reason (e.g. "null not allowed", "minValue") |

## Partial Fragment Composition

`PartialFragmentComposer.compose()` merges a base fragment with all its partial fragments
(IDs `baseFragId * 1_000_000 + 1` through `baseFragId * 1_000_000 + 10000`) using
last-write-wins semantics ordered by `lastChangeMs`.

### Typed Fragment Data Layout

**Fixed-size types** (BYTE, CHAR, INT, LONG, DOUBLE, BOOLEAN, REFERENCE):
```
per row:  [1-byte flag][N-byte comparable-encoded value]
```

**Variable-size types** (TEXT, BYTE_ARRAY):
```
[4-byte LE count N][N × 4-byte LE offsets][entries: flag(1) + len(4) + bytes]
```

Flag values: `0` = absent (row not touched by this partial), `1` = null, `2` = has value.
