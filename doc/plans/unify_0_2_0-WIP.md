# unify_0_2_0 — Working State

**Single source of truth** for the effort planned in [unify_0_2_0-PLAN.md](unify_0_2_0-PLAN.md).
Decisions and measurements land here first; module docs and
`doc/REQUIREMENTS.md` are updated in the same commit as each phase.

Status legend: ⬜ open · 🟦 in progress · ✅ done · ⛔ blocked

## Decisions log

| # | Date | Decision | Evidence |
|---|------|----------|----------|
| D-1 | 2026-12-30 | Interop: no new interop-tests module — the reference implementation (C++ master) is in-repo; in-module tag-gated integration tests (`mdb-jni`, `mdb-ipc`, `CppMasterInteropTest`) are the right shape. Document + formalize only. | PLAN.md §1; existing `@Tag("integration")` tests |
| D-2 | 2026-12-30 | Coverage scope = Java modules only; `native/` (C++ GoogleTest), `mdb-demos`, and integration/benchmark-tagged tests are OUT of the Java coverage floor. | native builds via CMake outside both reactors |
| D-3 | 2026-12-30 | Test-count home moves to README `Tests-N` shields (fresh run); the `doc/BUILD_COST_REPORT.md` table (198, stale — missing sql/stat/distributed) becomes history. | BUILD_COST_REPORT table vs current module set |
| D-4 | 2026-12-30 | `CODE_OVERVIEW.md` → `doc/ARCHITECTURE.md` rename (content kept); modules already having `doc/ARCHITECTURE.md` keep it and gain a REQUIREMENTS seed. | per-module doc survey @ dc6f1e2 |
| D-5 | 2026-12-30 | `publish-hotfix.yml` default branch → `release-v0.2.0-fix` (project is 0.2.0-SNAPSHOT). | pom.xml version |

## Baseline (measured)

| Metric | Value | Source |
|--------|-------|--------|
| Modules | 13 Maven top-level (21 Gradle projects incl. nested sql/stat/distributed + mdb-demos) | pom.xml, settings.gradle.kts @ dc6f1e2 |
| Test count (documented) | 198 (STALE — missing sql/stat/distributed) | doc/BUILD_COST_REPORT.md |
| Coverage floors | none (report-only gate) | ci.yml coverage-gate |
| Version | 0.2.0-SNAPSHOT (pom + gradle.properties) | pom.xml, gradle.properties |
| Deps | junit 5.11.4, assertj 3.26.3, jackson 2.17.2, lz4 1.8.0, snappy 1.1.10.7, zstd 1.5.6-8 | gradle.properties |

## Phase checklists

### Phase 1 — Structure & docs (closed 2026-12-31)
- [x] clone `doc/DOCUMENTATION_PRINCIPLES.md` (from lego-flow/PEX, MDB appendix)
- [x] `PROGRESS.md` (root, live status + key facts)
- [x] root AGENTS.md extended (Requirements Documentation, Standard Module Structure + Documentation Scoping, Build System Consistency, verification checklist; Coverage Policy + CI policy sections land in Phases 3/5)
- [x] per module (13 + 8 nested): `AGENTS.md` + `CLAUDE.md` symlink (native keeps its pair)
- [x] per module: `doc/REQUIREMENTS.md` seeded (10 new); ARCHITECTURE merge: 2 renames (mdb-cache, mdb-server-java CODE_OVERVIEW → ARCHITECTURE), 6 content merges (api/core/tx/stat/distributed/sql — unique sections ported, stale sections dropped with facts preserved in root known-issues), 5 untouched; COMPLIANCE where spec applies: mdb-shmem (layout ↔ header), mdb-server-java (server-variant matrix moved from root), mdb-distributed (protocol 20-29); root doc/COMPLIANCE.md → index
- [x] READMEs: `sql` + `mdb-demos` created; badge block (Java/Version/Tests/MIT) in all 18 leaf READMEs — seed counts, refreshed by fresh run in Phase 4 (D-3)
- [x] merge `docs/` into `doc/`: FRAGMENT_FORMAT + samples moved; CODE_OVERVIEW merged into doc/ARCHITECTURE.md (goals/decisions/known-issues; stale test table dropped per D-3); DISTRIBUTED unified (comprehensive reference + usage); `settings.gradle.kotlin_error_check` removed (untracked stray), stale `modules_list.txt` removed; sql/doc/MDB_EXTENSION.{md,plan} → sql/doc/plans/
- [x] commit + REQUIREMENTS entry

### Phase 2 — Build & deps (closed 2026-12-31)
- [x] `mdb-demos` in Maven reactor: `mdb-demos/pom.xml` (parent mdb, version-less ssg deps, slf4j via new root depMgmt entries + `slf4j.version` property); root pom `<module>mdb-demos</module>`; Gradle root `nonPublishedProjects` excludes it from `maven-publish` (dead no-op `afterEvaluate` block removed from its build.gradle.kts)
- [x] reactor consistency: 21 Gradle projects (13 top + 8 nested, incl. mdb-demos) ↔ 21 Maven modules (13 top-level incl. mdb-demos + 8 nested via aggregator POMs) + root — `mvn -q validate` and `./gradlew projects` both list the same set
- [x] dep pin alignment: assertj 3.26.3 → 3.27.3 (gradle.properties + root pom property) — matches the sibling project's unify_0_2_0 pin
- [x] commit + REQUIREMENTS entry (verification: `mvn clean compile -DskipTests` rc=0; `./gradlew compileTestJava` rc=0 with the new assertj)

### Phase 3 — Coverage policy (closed 2026-12-31)
- [x] Gradle jacoco wiring: root `build.gradle.kts` applies JaCoCo 0.8.14 to every non-aggregate subproject ONLY with `-PenableCoverage=true` (zero instrumentation cost otherwise); instrumentation includes `ssg.mdb.*`, excludes `ssg.mdb.demo.*`
- [x] baseline measured (fresh `clean test` run) → table below; aggregate 52.7 % over the 11 in-scope modules
- [x] `coverageFloors` map (below-80 % modules ratcheted to the next lower 5 % step; the rest ride the 80 % default) + aggregate floor 0.50 + `jacocoCoverageGate` task (last LINE counter of each module's jacocoTestReport.xml; missing exec hard-fails; tag-gated-only / contract-only / demo modules skipped with a log line)
- [x] pin tests: `FragmentReadCache` TTL clock seam + both-arm pins (mdb-cache); `VacuumTest` hold budget 100 → 1000 ms so the wait budget outlasts the CI load regime (mdb-server-java); audit found no other flips (ServerComplianceTest = 5 s deadline polling + hard assert; WriteQueueTest = 4× budget + close-time flush)
- [x] commit + REQUIREMENTS entry

Baseline table (measured 2026-12-31, JDK 25, JaCoCo 0.8.14 — full ledger: doc/plans/coverage/WIP_COVERAGE.md):

| module | line % | floor |
|--------|--------|-------|
| mdb-api | 50.00 | 50 |
| mdb-cache | 94.06 | 80 (default) |
| mdb-compression | 77.36 | 75 |
| mdb-core | 29.01 | 25 |
| mdb-distributed/core | 22.51 | 20 |
| mdb-distributed/server | 0/344 | — (tag-gated only) |
| mdb-ipc | 0/1054 | — (tag-gated only) |
| mdb-jni | 0/65 | — (tag-gated only) |
| mdb-server-java | 56.78 | 55 |
| mdb-shmem | 70.18 | 70 |
| mdb-stat/core | 47.11 | 45 |
| mdb-tx | 43.12 | 40 |
| sql/core | 55.13 | 55 |
| sql/server | 8.11 | 5 |
| **aggregate (11 in-scope modules)** | **52.7** | **50** |

### Phase 4 — Testing (closed 2026-12-31)
- [x] fresh full suite: Maven `mvn clean test` + Gradle `./gradlew clean test --rerun-tasks` — both **417 run / 57 skipped / 0 failures** on the identical test set. The asymmetry found while doing this (Maven ran the 32 `@Tag("integration")` cluster tests, Gradle excluded them) is fixed: Maven surefire now excludes `integration` by default (`surefire.excludedGroups` property, `-Pintegration` opt-in; the redundant copy in the `jacoco-coverage` profile removed) and Gradle gains the mirror opt-in `-PincludeIntegration=true`. Both gated opt-ins verified: 32 run / 2 skip (CppMasterInterop methods) in each reactor.
- [x] latch-based audit of all `Thread.sleep` sites (12 distinct): 2 fixes — `WriteQueueTest.timeoutFlush` now polls the volatile counter to a 5 s deadline (a fixed sleep + single assert can outrun the timer thread under load); `enqueueAndFlushBySize`'s sleep removed (the size-triggered flush is synchronous — the sleep was a misleading leftover). All others compliant: `ReadCacheTest.ttlEviction` (sleep is a LOWER bound > TTL; branch pinned Phase 3), `VacuumTest` (both holds audited; #8 fixed Phase 3), polling-with-deadline sites (ServerComplianceTest, JavaServerFunctionalTest shmem polls), TCP connects after `start()` (port bound synchronously — no refuse window), benchmark sites (gated).
- [x] badges = fresh counts (normal run): root 417; mdb-api 42→49, mdb-cache 32→34, mdb-server-java 78→150, sql/server 3→6, mdb-distributed/server 32→0 (tag-gated; gated suite documented in its README Test Run Policy); unchanged where equal.
- [x] integration/benchmark run policy documented per module: root AGENTS.md (3-tier gate table with per-reactor commands), doc/COMPLIANCE.md Test Run Policy, mdb-distributed README (gated cluster run), mdb-ipc / mdb-jni READMEs (native-required gated runs, both reactors).
- [x] gated-run infrastructure made real in BOTH reactors: Gradle now forwards `mdb.integration` / `mdb.benchmark` / `mdb.native.path` / `mdb.server.path` Gradle properties into the test JVM (mirrors Maven's `-Dmdb.*`); test JVM heap default 2g (overridable `-PmdbTestHeap`) + OOM heap dump — the Gradle default 512m OOMed the previously-dormant gated CrmBenchmarkTest, and it peaks above 1g.
- [x] first-ever gated benchmark run surfaced 1 latent bug: `commitDelta`'s `_delta_<uuid8>_of_<base>` naming adds 19 chars/level → chain depth 20 hits the 255-byte filesystem name limit (`File name too long`); recorded as root doc/ARCHITECTURE.md known issue 8; the materialization-cost benchmark depth range capped at 10 (feasible maximum is ~13).
- [x] commit + REQUIREMENTS entry

### Phase 5 — CI (closed 2026-12-31)
- [x] ci.yml re-shape (mirrors PEX/lego-flow): ubuntu-24.04 always-on single-platform build; `build-macos` (run-macos label) and `build-windows` (run-windows label) label-gated; `coverage-gate` is now the REAL Gradle gate (`./gradlew clean test -PenableCoverage=true jacocoTestReport jacocoCoverageGate`) on push to master/productize or PR with `run-coverage` (the old job was report-only: `mvn verify -Pjacoco-coverage` generated an aggregate with no floor check); `FORCE_JAVASCRIPT_ACTIONS_TO_NODE24: true`; all three workflows YAML-validated
- [x] publish-hotfix.yml default branch → `release-v0.2.0-fix` (D-5; version examples aligned to the 0.2.x line)
- [x] root AGENTS.md gains the CI Behavior section (label policy + real-gate policy)
- [x] commit + REQUIREMENTS entry

### Phase 6 — Final verification (closed 2026-12-31)
- [x] checklist (both builds green, gate passes, docs verified per DOCUMENTATION_PRINCIPLES §6):
  - `mvn clean test` — BUILD SUCCESS, 417 run / 57 skipped / 0 failures
  - `./gradlew clean test --rerun-tasks -PenableCoverage=true jacocoTestReport jacocoCoverageGate` — BUILD SUCCESS, 417 run / 57 skipped / 0 failures (identical set); coverage-gate PASS (11 in-scope, aggregate 52.7 % ≥ 50 %)
  - structural doc check across all 19 leaves + 3 aggregators: README/AGENTS/CLAUDE-symlink/pom/build.gradle.kts + doc tiers (aggregators own nested doc/), Tests badges, compliance homes, no dates in current-state docs — ALL PASSED (the one gap found, `native/doc/REQUIREMENTS.md`, was seeded in this phase)
- [x] PROGRESS.md closed-out summary
- [x] WIP.md frozen

---

**WIP FROZEN 2026-12-31.** All phases closed. History lives in
`doc/REQUIREMENTS.md`; the coverage ledger continues in
`doc/plans/coverage/WIP_COVERAGE.md` (append-only, floor ratchets).
