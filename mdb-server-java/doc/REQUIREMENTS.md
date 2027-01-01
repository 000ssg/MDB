# mdb-server-java — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 1 — module doc tier (2026-12-31)

### Changes
- Module doc tier added (AGENTS.md + CLAUDE.md symlink + doc/REQUIREMENTS.md +
  README badge block) as part of bring-the-project-to-lego-flow-master
  discipline (doc/plans/unify_0_2_0-PLAN.md).
- doc/CODE_OVERVIEW.md renamed to doc/ARCHITECTURE.md (content preserved). Added doc/COMPLIANCE.md — the server-variant feature matrix moved here from root doc/COMPLIANCE.md, which is now an index.

### Test Count Home
- README `Tests` badge (seed value from the last recorded run; refreshed by a
  fresh full-suite run in unify_0_2_0 Phase 4).

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
- Coverage policy: LINE floor 55 % (baseline 56.78 %).
- Timing audit: `VacuumTest.concurrentVacuumAndWrite_vacuumCompletesFirst`
  asserted `elapsed >= 50` against a 100 ms write-lock hold — a 50 % flip
  window under CI load. The hold was raised to 1000 ms so the wait budget
  outlasts the load regime (the main thread must call `lockRead` inside the
  window, else the elapsed assertion flips).
- Ledger: doc/plans/coverage/WIP_COVERAGE.md.

---

## Commit: unify_0_2_0 Phase 4 — testing (2026-12-31)

### Changes
- Gated benchmark suite (first-ever run, `-Pmdb.benchmark=true`):
  - Test JVM heap: the Gradle default 512m OOMed `CrmBenchmarkTest`
    in-memory variants (it peaks above 1g too). Root `build.gradle.kts` now
    sets the test-heap default to 2g (overridable `-PmdbTestHeap`) with an
    OOM heap dump to `build/`.
  - Latent bug surfaced: `FileFragmentStore.commitDelta` names the result
    `_delta_<uuid8>_of_<base>` — 19 chars added per chained level; the
    depth-20 materialization benchmark hit the 255-byte filesystem name limit
    (`File name too long`). Recorded as root `doc/ARCHITECTURE.md` known
    issue 8; the benchmark depth range is capped at 10 (feasible maximum is
    ~13).
- Gated-run commands documented in READMEs where the suite is gated
  (property/tag), both reactors.
