# mdb-tx Architecture

## Purpose

`mdb-tx` implements optimistic-concurrency transaction management over any `FragmentStore`.
It provides snapshot isolation, version-based conflict detection, nested transactions,
structured-fragment commit validation, type validation, and a `_temp` namespace exclusion filter.

## Component Diagram

```mermaid
graph TD
    App["Application"]
    TFS["TransactionalFragmentStore"]
    TM["TransactionManager"]
    TMI["TransactionManagerImpl"]
    TXI["TransactionImpl"]
    CD["ConflictDetector"]
    DCD["DefaultConflictDetector"]
    FS["FragmentStore"]
    FR["FragmentRegistry"]

    App --> TFS
    App --> TM
    TM --> TMI
    TMI --> TXI
    TMI --> CD
    CD --> DCD
    TMI --> FS
    TMI --> FR
    TFS --> FS
```

## Transaction Lifecycle

```mermaid
stateDiagram-v2
    [*] --> Active : begin / beginNested
    Active --> Committed : commit
    Active --> RolledBack : rollback
    Committed --> [*]
    RolledBack --> [*]
```

## Conflict Detection Flow

```mermaid
sequenceDiagram
    participant App
    participant TMI as TransactionManagerImpl
    participant Store as FragmentStore
    participant CD as ConflictDetector

    App->>TMI: commit(tx, target)
    TMI->>TMI: version check per fragment
    alt version conflict
        TMI->>App: ConflictException
    end
    TMI->>Store: load(txFragment)
    TMI->>Store: load(baseFragment)
    TMI->>CD: isConflict(id, txData, baseData)
    alt content conflict
        TMI->>App: ConflictException
    end
    TMI->>Store: save to targetSnapshot
    TMI->>Store: delete tx snapshot fragments
    TMI->>App: success
```

## Nested Transactions

```mermaid
graph TD
    Live["Live snapshot (empty string)"]
    OuterSnap["_tx_outerID snapshot"]
    InnerSnap["_tx_innerID snapshot"]

    InnerSnap -->|"commit inner -> outer"| OuterSnap
    OuterSnap -->|"commit outer -> live"| Live
```

Inner tx reads fall back to outer tx snapshot, which in turn falls back to live.

## Transaction Lifecycle

| Class | Role |
|-------|------|
| `Transaction` | Interface: id, txSnapshot, baseSnapshot, parent, startVersion, writtenFragments |
| `TransactionImpl` | Package-private mutable state; `recordWrite()` adds to written set |
| `Transactions` | Public factory for creating `Transaction` instances from external modules |
| `TransactionManager` | Interface: begin, beginNested, commit, rollback |
| `TransactionManagerImpl` | Full implementation; version counter, conflict hooks, structured validation, type validation |
| `TransactionalFragmentStore` | Per-call decorator: routes reads/writes through the active transaction; falls back to base snapshot on reads |
| `ConflictDetector` | Extension point for content-based conflict resolution (default: always false) |
| `DefaultConflictDetector` | `INSTANCE` singleton; no-op content check |
| `PartialFragmentComposer` | Assembles multi-fragment partial views for structured fragments |

## Commit Steps

```
begin(baseSnapshot)                    → tx with _tx_<id>_v<ver> snapshot
  store.withTransaction(tx)
  store.save(…) / store.load(…)       → writes to tx snapshot; reads from tx then base
  store.withTransaction(null)
commit(tx, targetSnapshot)
  1. flush tx snapshot from write-behind cache
  2. nested conflict check (vs parent's written set)
  3. version conflict check (fragmentVersions[path] > tx.startVersion?)
  4. structured fragment commit validation (countModified == 0, no MODIFIED row flags)
  5. type validation (via TableDescriptorStore if wired)
  6. content conflict check (via ConflictDetector hook)
  7. merge: store.save(targetId, txFragment) / store.delete(targetId)
  8. cleanup tx snapshot fragments
```

## Thread Safety

Fragments in the `_temp` namespace are silently skipped during step 7 (merge). They ARE cleaned
up in step 8 (deleted from the tx snapshot). This is the correct behaviour: ephemeral data
should vanish at transaction end, never reaching live storage.

## Tests

`TransactionalFragmentStore` uses a `volatile currentTx` field. The store is designed for
single-thread use. If two threads share one store instance, they share the same transaction, which
can lead to interleaved operations. Use one store instance per thread.

## Test Suites

Tests are in `src/test/java/ssg/mdb/tx/`:
- `TransactionTest` — commit visibility, rollback, read fallback, delete, multiple
  fragments, conflict detection, nested transactions, exists, custom conflict detector, isolation
- `TransactionModeTest` — SERVER_SIDE mode enforcement
- `TemporaryNamespaceTest` — _temp excluded from commit, cleaned on rollback
- `TransactionsFactoryTest` — `Transactions.create()`, `close()` delegation, `currentTransaction()`
