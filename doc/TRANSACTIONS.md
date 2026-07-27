# Transaction Manager Design

## 1. Overview and Motivation

The `mdb-tx` module adds snapshot-isolated, optimistic-concurrency transaction management on top
of any `FragmentStore`. Without transactions, concurrent writers can interleave fragment writes
without coordination. With `mdb-tx`, each transaction works in its own private snapshot and only
merges into the shared store at commit time, with conflict detection to prevent lost updates.

## 2. Transaction Lifecycle

```
begin(baseSnapshot)
  |
  v
[Active] --> save/load/delete (routed through tx snapshot)
  |
  +---> commit(tx, targetSnapshot) --> conflict check --> merge --> cleanup --> [Committed]
  |
  +---> rollback(tx) --> delete tx snapshot fragments --> [RolledBack]
```

## 3. Snapshot Model

Each transaction is assigned a unique 12-character hex ID. Its private staging area is the
snapshot named `_tx_<id>`. For example:

```
_live/ns/tbl/col/0.frag         <- live (base) data
_tx_abc123def456/ns/tbl/col/0.frag  <- staged write in transaction abc123def456
```

`FragmentId.toPath()` maps empty string to `_live` as the directory prefix.

## 4. Read Routing

When a `TransactionalFragmentStore` has an active transaction:

1. Construct `txFragmentId` (same namespace/table/column/fragmentId, snapshot = tx snapshot).
2. If `txFragmentId` is in `writtenFragments`: return from tx snapshot (null = deleted in tx).
3. Otherwise: fall back to base snapshot (empty string = live, or parent's tx snapshot for nested).

## 5. Conflict Detection

### Version-based (always active)

- Global `AtomicLong globalVersion` incremented on every commit.
- `ConcurrentHashMap<String, Long> fragmentVersions` maps fragment path → last commit version.
- At commit time: for each written fragment, if `fragmentVersions[path] > tx.startVersion()`, conflict.

### Content-based (extension point)

- `ConflictDetector.isConflict(id, txData, originalData)` called after version check passes.
- Default `DefaultConflictDetector` always returns `false`.
- Replace to implement domain-specific merge logic (e.g. non-overlapping row-range appends).

## 6. Nested Transactions

Inner tx base snapshot = parent's `txSnapshot`. Commit target = parent's `txSnapshot`.

Conflict rule for nested tx: if the parent tx also wrote the same logical fragment (same
namespace/table/column/fragmentId), the inner commit throws `ConflictException`.

The version counter is not used for nested tx conflicts — version tracks commits to snapshots
that exist in `fragmentVersions`, which only includes live-snapshot commits.

## 7. Performance Impact

| Mode | Overhead per operation | Best for |
|------|----------------------|----------|
| No-tx | None (direct delegate) | Maximum throughput, no isolation |
| Per-op tx | ~2x (begin+commit wrapper, conflict check) | Single-op isolation |
| Batch tx | Amortized per commit | Many writes, one atomically visible commit |

## 8. Benchmark Results

Run with: `mvn test -pl mdb-tx -Dmdb.integration=true -Dmdb.native.path=<path>`

Results are written to `/tmp/mdb_tx_benchmark.txt` after the run.

(Fill in after running benchmarks.)

## 9. Recommendations

- Use **batch tx** when writing multiple fragments that must be atomically visible.
- Use **no-tx** for read-only workloads or when the application manages its own concurrency.
- Use **per-op tx** only when each write must be individually committed and rollback-capable.
- **Nested tx** is useful for sub-operations within a larger atomic unit (e.g. building an index
  inside a transaction that also writes the base data).

## 10. Extension Points

### ConflictDetector

Implement `ssg.mdb.tx.ConflictDetector` and pass to `TransactionManagerImpl` constructor:

```java
TransactionManagerImpl txMgr = new TransactionManagerImpl(store, registry, (id, txData, base) -> {
    // return true to abort commit with ConflictException
    return someBusinessLogic(id, txData, base);
});
```

Use cases:
- Allow concurrent appends to the same column if row ranges do not overlap.
- Always conflict on specific "sensitive" columns regardless of version.
- Log conflicts for auditing without blocking.
