# PROGRESS — unify_0_2_0

Live status of the unify_0_2_0 effort. FROZEN after Phase 6
(closed 2026-12-31); history lives in `doc/REQUIREMENTS.md`.

## Phase status

- [x] Phase 0: branch `unify_0_2_0` + plan + WIP (2026-12-30)
- [x] Phase 1: structure & docs (2026-12-31)
- [x] Phase 2: build & deps (2026-12-31)
- [x] Phase 3: coverage policy (2026-12-31)
- [x] Phase 4: testing (2026-12-31)
- [x] Phase 5: CI (2026-12-31)
- [x] Phase 6: final verification + docs sync (2026-12-31) — CLOSED

## CLOSURE (2026-12-31)

- Branch `unify_0_2_0` complete: 6 commits (Phase 1 → Phase 6). Do NOT
  push — push is owner-authorized only.
- Final state: 21 Gradle projects ↔ 21 Maven modules (13 top-level incl.
  mdb-demos + 8 nested) in both reactors + `native` (C++, outside the
  Java reactors); **417 tests / 57 skipped / 0 failures in BOTH reactors**
  (identical test set); coverage gate PASS (11 in-scope modules, aggregate
  52.7 % ≥ 50 % floor; 10 ratcheted module floors).
- Docs: full lego-flow tier on every module (README badge + AGENTS +
  CLAUDE symlink + doc/ARCHITECTURE + doc/REQUIREMENTS; COMPLIANCE where a
  spec applies: mdb-shmem, mdb-server-java, mdb-distributed, root index);
  structural check passed across all 19 leaves + 3 aggregators.

## Key facts (verified)

- JDK 25 (Temurin), Gradle 9.6.1, Maven via sdkman; groupId `ssg`,
  version-less inter-module deps.
- Coverage: Gradle `jacocoCoverageGate` (Phase 3), `-PenableCoverage=true`
  opt-in JaCoCo 0.8.14; `native/`, `mdb-demos`, integration/benchmark-tagged
  tests out of scope (D-2); tag-gated-only and contract-only modules skipped
  with a log line. Floors/ledger: `doc/plans/coverage/WIP_COVERAGE.md`.
- Gated suites (3 tiers): `@Tag("integration")` cluster
  (`mvn test -Pintegration` / `-PincludeIntegration=true`),
  `@EnabledIfSystemProperty("mdb.integration")` (native build required),
  `@Tag("benchmark")` + `mdb.benchmark` — excluded from the normal run in
  both reactors; both reactors run the SAME normal-run test set (Phase 4).
- CI: ubuntu always-on; run-macos / run-windows / run-coverage labels;
  coverage gate is a REAL gate (Phase 5).
- Integration/benchmark tests stay tag-gated; the release hotfix branch is
  `release-v0.2.0-fix` (D-5).
