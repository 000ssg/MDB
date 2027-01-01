# mdb-core — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 1 — module doc tier (2026-12-31)

### Changes
- Module doc tier added (AGENTS.md + CLAUDE.md symlink + doc/REQUIREMENTS.md +
  README badge block) as part of bring-the-project-to-lego-flow-master
  discipline (doc/plans/unify_0_2_0-PLAN.md).
- doc/ARCHITECTURE.md extended with the component table and data flow that lived in the former doc/CODE_OVERVIEW.md (content preserved, file removed).

### Test Count Home
- README `Tests` badge (seed value from the last recorded run; refreshed by a
  fresh full-suite run in unify_0_2_0 Phase 4).

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
- Coverage policy: LINE floor 25 % (baseline 29.01 % — biggest gap in the reactor; test work target to climb toward the 80 % uniform target). Ledger: doc/plans/coverage/WIP_COVERAGE.md.

## Commit: coverage climb — 29.01 % → 98.7 % (2027-01-01)

### Changes
- Floor: LINE floor 25 % → 90 % in root `build.gradle.kts` `coverageFloors`
  (measured 98.7 % — the next lower 5 % step). Ledger:
  doc/plans/coverage/WIP_COVERAGE.md (re-measurement section).
- 45 in-module tests added (27 → 72; README Tests badge):
  - `TypeValidatorTest` (13): fixed/variable row validation against
    `ColumnDescriptor` constraints — null flags, min/max, maxLength/pattern,
    maxBytes, fail-fast vs collect-all, REFERENCE integrity (incl. the
    dangling-reference arm), truncated-layout defensive arms.
  - `ColumnValueCodecRankTest` (11): `computeRanks` (nulls last, sign-biased
    unsigned order), rank-prefix round-trips, `addRankPrefixesFixed` /
    `addRankPrefixesVariable` re-encoding, `searchFixedIndexed` over all six
    `FragmentSearchOp`s, `fixedValueSize` per type.
  - `JsonTableDescriptorStoreTest` (5): full-attribute JSON round-trip
    (incl. REFERENCE + BYTE_ARRAY columns), _live fallback, overwrite,
    corrupt-file → MdbException.
  - `ColumnDataManagerTest` (6): fragment splitting (partial tail),
    reassembly, missing-fragment skip, delete.
  - `DbScannerTest` (3), `SnapshotRegistryTest` (3).
  - `DatabaseImplTest` (+3): dropSnapshot/dropDatabase with data, the live
    `fragmentCount` accessor. `FragmentRegistryTest` (+1): `unregisterAll`.
- The 7 remaining missed lines are defensive / dead arms (breakdown in the
  ledger's re-measurement section).
- Latent finding, NOT fixed (out of scope for test work):
  `ColumnValueCodec.addRankPrefixesVariable` guards a negative entry length
  in its value-collection loop but not in its output loop — a malformed
  fragment with a negative length would throw ArrayIndexOutOfBoundsException.
- Verification: module run 98.7 % LINE (72 / 0 / 0); full gate PASS
  (mdb-core 98.7 / floor 90, AGGREGATE 58.6 % / floor 55 % over 11 in-scope
  modules); `mvn clean test` = 462 / 0 / 0; `./gradlew clean test` =
  462 / 0 / 0 (dual-reactor parity).
