# SQL Bridge — Requirements & Design Decisions

## 1. Original Request

> Add SQL engine bridge module enabling MDB to serve as the storage backend for a SQL execution
> engine (PEX-SQL). All changes additive — no breaking changes to existing `mdb-*` modules.

## 2. Requirements

| ID | Requirement | Status |
|----|-------------|--------|
| R1 | Expose row-oriented CRUD (insert/scan/update/delete) over MDB column storage | ✅ Done |
| R2 | Row identity as single opaque `long` — SQL engine must not manage (fragmentId, rowIndex) pairs | ✅ Done |
| R3 | DECIMAL type with comparable byte encoding for correct sort order | ✅ Done |
| R4 | Full SQL DDL type-name mapping (INTEGER, DECIMAL, TIMESTAMP, VARCHAR, BLOB, …) | ✅ Done |
| R5 | Schema read/write API (createTable, addColumn, dropColumn, renameTable, dropTable) | ✅ Done |
| R6 | Schema change notification events (DDL observer pattern) | ✅ Done |
| R7 | Append-only stream ingest with event timestamps and auto-flush | ✅ Done |
| R8 | Zero changes to existing mdb-* modules (additive only) | ✅ Done (only DECIMAL added to ColumnType, scale/precision/sqlTypeName fields to ColumnDescriptor) |
| R9 | No new persistence format, no new IPC — delegate to FragmentStore | ✅ Done |

## 3. Design Decisions

| Decision | Alternatives Considered | Rationale |
|----------|------------------------|-----------|
| Row ID as `(fragmentId << rowBits) \| rowIndex` bit-split | UUID, sequential long, (fragId,rowIdx) pair tuple | Reuses existing REFERENCE encoding; fits in single `long`; reversible without lookup table |
| DECIMAL → variable-size byte array with sign+scale+magnitude | Native `BigDecimal` object, DOUBLE approximation | Comparable bytes enable MDB's binary search; avoids floating-point precision loss |
| `BufferingStreamIngester` prepends `_ts` LONG column | No timestamp, application-managed timestamp column | Event time is always needed for stream queries; standardised position simplifies SQL schema bootstrap |
| `SchemaChangePublisher` wraps `SchemaEditor` (decorator) | Direct hooks in MdbSchemaEditor, event bus | Decorator keeps SchemaEditor simple; listeners are optional; testable in isolation |
| `rowBits` from first `unique=true` column (default 32) | Fixed 32 bits, configurable per-store | Reuses existing ColumnDescriptor.rowBits; consistent with REFERENCE columns |
| Date/Time stored as LONG (epoch ms/day) | Dedicated DATE/TIME types | MDB stores raw bytes; SQL layer adapter converts; avoids type proliferation in mdb-api |
| `sql/server` separate from `sql/core` | Merge into single module | `sql/server` depends on `mdb-server-java` (heavy); `sql/core` keeps lightweight for client-side use |

## 4. Module Dependency Rationale

The three-layer split follows the same principle as the existing mdb-* modules:

- **`sql/api`**: zero-dependency contracts; lets the SQL engine depend only on interfaces without
  pulling in any MDB implementation. A SQL engine could swap the storage backend by replacing
  the `RowStore` implementation.

- **`sql/core`**: depends on `mdb-core` for `ColumnDataManager` and `TableDescriptorStore`;
  implements all interfaces from `sql/api`. Kept lightweight so it can be used on the client
  side of an IPC split.

- **`sql/server`**: depends on `mdb-server-java` for `FileFragmentStore` and server infrastructure.
  Only the server process needs this module; client-side code stays free of the heavy server
  dependency tree.

## 5. Out of Scope (for this plan)

- **SQL parser / query planner / executor** — handled by the PEX-SQL project; MDB only provides storage.
- **Transaction management (MVCC)** — future extension via delta snapshots; current implementation
  delegates to `mdb-tx` if wired in.
- **Index-accelerated JOINs** — future; MDB binary search is predicate-push only (min/max range on structured fragments).
- **Column statistics / query cost estimation** — future; no histogram or NDV support yet.

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
(nested sub-modules — this aggregator owns their `doc/` tier)

- sql/core: LINE floor 55 % (baseline 55.13 %).
- sql/server: LINE floor 5 % (baseline 8.11 % — 37-line module; `RowIdEncoder` round-trips tested).
- sql/api: contract-only (no in-module tests) — the gate skips it like a 0/0 module.
- Floors live in root `build.gradle.kts` `coverageFloors`; ledger: root `doc/plans/coverage/WIP_COVERAGE.md`.
