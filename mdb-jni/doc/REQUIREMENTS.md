# mdb-jni — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 1 — module doc tier (2026-12-31)

### Changes
- Module doc tier added (AGENTS.md + CLAUDE.md symlink + doc/REQUIREMENTS.md +
  README badge block) as part of bring-the-project-to-lego-flow-master
  discipline (doc/plans/unify_0_2_0-PLAN.md).
- doc/ARCHITECTURE.md unchanged.

### Test Count Home
- README `Tests` badge (seed value from the last recorded run; refreshed by a
  fresh full-suite run in unify_0_2_0 Phase 4).

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
- Coverage policy: every test is `@EnabledIfSystemProperty("mdb.integration")`-gated — none runs in the normal (CI) run, so the gate skips this module in the normal run (tag-gated-only policy) and coverage is measured in the gated run. Ledger: doc/plans/coverage/WIP_COVERAGE.md.

---

## Commit: unify_0_2_0 Phase 4 — testing (2026-12-31)

### Changes
- README: the `@EnabledIfSystemProperty("mdb.integration")`-gated integration run documented for BOTH reactors (`mvn test -Dmdb.integration=true -Dmdb.native.path=...` / `./gradlew :mdb-jni:test -Pmdb.integration=true -Pmdb.native.path=...`); Gradle-side property forwarding added in root `build.gradle.kts`.