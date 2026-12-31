# PROGRESS — unify_0_2_0

Live status of the unify_0_2_0 effort. Frozen (closed-out summary) after
Phase 6; history lives in `doc/REQUIREMENTS.md`.

## Phase status

- [x] Phase 0: branch `unify_0_2_0` + plan + WIP (2026-12-30)
- [x] Phase 1: structure & docs (2026-12-31)
- [x] Phase 2: build & deps (2026-12-31)
- [x] Phase 3: coverage policy (2026-12-31)
- [x] Phase 4: testing (2026-12-31)
- [x] Phase 5: CI (2026-12-31)
- [ ] Phase 6: final verification + docs sync

## Key facts

- 13 Maven top-level modules (incl. `mdb-demos` from Phase 2) + 8 nested
  Gradle leaves + `native` (C++, outside the Java reactors).
- Test-count home: README `Tests` shields; the `doc/BUILD_COST_REPORT.md`
  table (198) is stale history (D-3).
- Coverage: Gradle `jacocoCoverageGate` (Phase 3), `native/`, `mdb-demos`,
  and integration/benchmark-tagged tests out of scope (D-2).
- Integration/benchmark tests stay tag-gated (`-Dmdb.integration=true` /
  `-Dmdb.benchmark=true`), excluded from the normal CI run.
