# mdb-api — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 1 — module doc tier (2026-12-31)

### Changes
- Module doc tier added (AGENTS.md + CLAUDE.md symlink + doc/REQUIREMENTS.md +
  README badge block) as part of bring-the-project-to-lego-flow-master
  discipline (doc/plans/unify_0_2_0-PLAN.md).
- doc/ARCHITECTURE.md extended with the type catalog, validation rules, and nibble-flag layout that lived in the former doc/CODE_OVERVIEW.md (content preserved, file removed).

### Test Count Home
- README `Tests` badge (seed value from the last recorded run; refreshed by a
  fresh full-suite run in unify_0_2_0 Phase 4).

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
- Coverage policy: LINE floor 50 % (baseline 50.00 %, ratcheted to the next lower 5 % step) in root `build.gradle.kts` `coverageFloors`, enforced by `jacocoCoverageGate` with `-PenableCoverage=true`. Ledger: doc/plans/coverage/WIP_COVERAGE.md.
