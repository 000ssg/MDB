# mdb-demos — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 1 — module doc tier (2026-12-31)

### Changes
- Module doc tier added (AGENTS.md + CLAUDE.md symlink + doc/REQUIREMENTS.md +
  README badge block) as part of bring-the-project-to-lego-flow-master
  discipline (doc/plans/unify_0_2_0-PLAN.md).
- doc/ARCHITECTURE.md created (demo-scope module: built + tested, excluded from coverage and publishing).

### Test Count Home
- README `Tests` badge (seed value from the last recorded run; refreshed by a
  fresh full-suite run in unify_0_2_0 Phase 4).

---

## Commit: unify_0_2_0 — Phase 2 (build & deps) (2026-12-31)

### Changes
- Module added to the Maven reactor (`mdb-demos/pom.xml`, parent `ssg:mdb`).
  Excluded from publish in both build systems: Gradle root
  `nonPublishedProjects`; Maven jar is built but never deployed (demo scope).
- Dead no-op `afterEvaluate` publish block removed from build.gradle.kts.

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
- Coverage policy: out of scope for the Java coverage floor (demo apps, decision D-2); the gate excludes the module from instrumentation and the floor computation.
