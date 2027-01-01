# MDB — unify_0_2_0: Clone lego-flow master Discipline

**Status**: active — execution tracked in [WIP.md](unify_0_2_0-WIP.md)
**Start**: 2026-12-30 · **Branch**: `unify_0_2_0` (cut from `master` incl. `cleanup-1`)
**Reference**: lego-flow `master` — structure and policy only. MDB keeps its own
domain (fragment storage, shared memory, compression, transactions, distributed).

## 1. Intent

Same as PEX — bring MDB to lego-flow master discipline:

1. **Structure & docs** — per-module `AGENTS.md` + symlinked `CLAUDE.md`,
   `doc/{ARCHITECTURE,REQUIREMENTS,COMPLIANCE}.md` (ARCHITECTURE already exists
   in most modules; CONVERT `CODE_OVERVIEW.md`), badge READMEs,
   `doc/DOCUMENTATION_PRINCIPLES.md`, `doc/plans/` + WIP, `PROGRESS.md`.
2. **Build & deps** — dual reactor consistency (`mdb-demos` is Gradle-only today),
   version pinning (already `version=0.2.0-SNAPSHOT` in gradle.properties).
3. **Coverage policy** — real per-module line floors + aggregate floor with
   `jacocoCoverageGate` (lego-flow pattern). `native/` (C++, GoogleTest) stays
   OUT of the Java coverage scope; integration/benchmark tags excluded.
4. **Testing** — latch-based audit; integration tests stay `@Tag("integration")`
   gated (`-Dmdb.integration=true`), excluded from the normal CI run — document
   the policy.
5. **CI pipeline** — lego-flow-shaped label/tag-controlled tasks: ubuntu
   always-on, `run-macos`/`run-windows`/`run-coverage` labels, coverage gate on
   push or label, release on `v*`, hotfix on dispatch.

**Interop**: MDB's Java↔C++ interop already exists in-project
(`mdb-jni`/`mdb-ipc` integration tests + `CppMasterInteropTest`, tag-gated).
No new interop-tests module: the reference implementation IS the in-repo C++
server, so in-module tag-gated tests are the right shape. The plan documents
and formalizes this (build policy + doc sync) rather than adding a module.
MDB-SQL-side interop (PEX↔MDB↔MDB-SQL) lives on the MDB-SQL branch.

## 2. Gap matrix (measured 2026-12-30, `unify_0_2_0` @ dc6f1e2)

| Area | lego-flow master | MDB today | Gap |
|------|------------------|-----------|-----|
| Root docs | principles + REQUIREMENTS in `doc/`, PROGRESS.md | `doc/` already rich (ARCHITECTURE, COMPLIANCE, REQUIREMENTS, BENCHMARK_ANALYSIS, …); `docs/` duplicate dir (CODE_OVERVIEW, DISTRIBUTED, FRAGMENT_FORMAT, samples) | principles/progress missing; doc/docs split |
| Module docs | per module: README + AGENTS + CLAUDE + doc/{ARCHITECTURE,COMPLIANCE,REQUIREMENTS} | READMEs (11/13, missing: `sql`, `mdb-demos`); `doc/ARCHITECTURE.md` in 9 modules; `CODE_OVERVIEW.md` in 6; **AGENTS/CLAUDE only in mdb-cache + native**; `mdb-demos/doc/` empty | module tier incomplete; naming split |
| Root AGENTS.md | full guide (scoping, structure, build, test, CI, checklist) | 237-line dev guide (good base) | extend to full guide |
| Build | all modules in both reactors; version property | `mdb-demos` Gradle-only; version in gradle.properties ✓ | add demos to Maven reactor |
| Coverage | `coverageFloors` + gate (80 % default), Gradle jacoco, gate job | Maven-only jacoco profile, no check; CI coverage-gate = report-only (uploads `target/site/jacoco-aggregate/`, no floor) | no enforcement |
| Test counts | README shield, fresh-run verified | counts live in `doc/BUILD_COST_REPORT.md` table (198 total, stale — modules sql/stat/distributed absent) + older `doc/REQUIREMENTS.md` numbers | no badge home; stale |
| CI | label policy; coverage push-or-label; release `v*`; hotfix dispatch | build matrix ubuntu+macos always-on; `run-windows` label; coverage-gate always-on (inverted `skip-coverage`); release + hotfix present (hotfix default branch `release-v0.1.0-fix` — stale for 0.2.0 line) | re-shape; hotfix default |
| Strays | clean tree | `settings.gradle.kotlin_error_check`, `modules_list.txt` (stale), `doc/`+`docs/` split | remove/merge |

## 3. Phase plan

Every phase ends with: a commit, a WIP.md entry, a `doc/REQUIREMENTS.md`
entry (append-only), and module doc updates where applicable.

| Phase | Scope | Why this order |
|-------|-------|----------------|
| 0 | branch + this plan + WIP (done 2026-12-30) | planning before work |
| 1 | **Structure & docs** — clone `doc/DOCUMENTATION_PRINCIPLES.md`; per-module `AGENTS.md` + `CLAUDE.md` symlink (13 modules, `native` keeps its pair); `doc/REQUIREMENTS.md` per module (seeded from root history); convert `CODE_OVERVIEW.md` → `doc/ARCHITECTURE.md` where no ARCHITECTURE exists (keep CODE_OVERVIEW content, rename per naming); add `doc/COMPLIANCE.md` where a spec applies (shmem layout, fragment format); READMEs for `sql` + `mdb-demos` + badge block everywhere; `PROGRESS.md`; merge `docs/` into `doc/`; remove strays (`settings.gradle.kotlin_error_check`, stale `modules_list.txt`) | structural first (owner directive) |
| 2 | **Build & deps** — `mdb-demos` into Maven reactor (demo scope, excluded from install); verify all 21 Gradle projects + 13 Maven modules consistent; dep pin alignment (assertj 3.26.3 → align with sibling decision) | dual-build consistency before coverage wiring |
| 3 | **Coverage policy** — Gradle jacoco (`-PenableCoverage=true`), `coverageFloors` + `jacocoCoverageGate` (default 80 %, baseline ratcheted floors; scope = Java modules only; `native`, `mdb-demos`, integration-tagged tests out of scope); measure baseline; pin tests for timing-flipping branches (shmem/IPC timing paths are the main candidates) | needs Phases 1-2 |
| 4 | **Testing** — fresh full-suite verification (Maven + Gradle, integration/benchmark excluded as today); latch-based audit; move the test-count home to README badges (fresh numbers); document integration/benchmark run policy in module docs | after coverage wiring (same fresh run feeds the baseline) |
| 5 | **CI** — re-shape `ci.yml` (label policy; real coverage-gate job on push or `run-coverage`); `publish-hotfix.yml` default branch → `release-v0.2.0-fix` (0.2.0 line); `release.yml` verified | CI encodes final behavior |
| 6 | **Final verification + docs sync** — checklist per DOCUMENTATION_PRINCIPLES §6 (structural/numerical/semantic); PROGRESS.md summary; WIP frozen | evidence before closing |

### Phase 3 sub-steps (coverage)

1. measure: `./gradlew test -PenableCoverage=true jacocoTestReport` (fresh run;
   integration/benchmark tags excluded — they are not part of the normal suite);
2. per-module line % → WIP.md baseline table;
3. floors: 80 % default; below-80 % modules floored at next lower 5 % step;
4. pin tests for timing-flipping branches (deterministic both-arm tests);
5. ledger: `doc/plans/coverage/WIP_COVERAGE.md`.

## 4. Documentation deliverables

| Artifact | Location |
|----------|----------|
| Doc policy (cloned) | `doc/DOCUMENTATION_PRINCIPLES.md` |
| Per module | `<module>/AGENTS.md`, `CLAUDE.md` (symlink), `doc/{ARCHITECTURE,REQUIREMENTS[,COMPLIANCE]}.md` |
| Root | `doc/REQUIREMENTS.md` (existing), `PROGRESS.md`, `README.md` badge block |
| Coverage ledger | `doc/plans/coverage/WIP_COVERAGE.md` |
| Effort tracking | `doc/plans/unify_0_2_0-WIP.md` |

## 5. Working rules

1. Evidence gate: counts/floors only from fresh runs.
2. Current-state docs hold no dates/run narratives; history → `doc/REQUIREMENTS.md`.
3. `CLAUDE.md` is a symlink, never a copy.
4. No mixed-scope commits; every commit updates root `doc/REQUIREMENTS.md`
   (summary + REFERENCES) and affected module entries.
5. **Never `git push`** — inform the owner and wait.
6. Integration/benchmark tests stay tag-gated; a floor must not depend on them.
7. After Phase 6, WIP.md is frozen (history → REQUIREMENTS.md / PROGRESS.md).
