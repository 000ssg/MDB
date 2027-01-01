# mdb-cache — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 1 — module doc tier (2026-12-31)

### Changes
- Module doc tier added (AGENTS.md + CLAUDE.md symlink + doc/REQUIREMENTS.md +
  README badge block) as part of bring-the-project-to-lego-flow-master
  discipline (doc/plans/unify_0_2_0-PLAN.md).
- doc/CODE_OVERVIEW.md renamed to doc/ARCHITECTURE.md (content preserved; Test Suites section now count-free — the README badge is the count home).

### Test Count Home
- README `Tests` badge (seed value from the last recorded run; refreshed by a
  fresh full-suite run in unify_0_2_0 Phase 4).

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
- Coverage policy: rides the 80 % default LINE floor (baseline 94.06 %).
- Pin tests for the TTL expiry branch (`clock.getAsLong() > entry.expireAt`,
  lazy read-time check in `FragmentReadCache.get()`): package-private clock
  seam `FragmentReadCache.setClockForTesting(LongSupplier)` +
  `restoreClockForTesting`; `ReadCacheTest.ttlNotExpiredAtDeadlineMinusOneMs`
  and `ttlExpiredAtDeadlinePlusOneMs` pin both arms 1 ms on each side of the
  deadline. The sleep-based `ttlEviction` remains as a real-time sanity check
  — a `Thread.sleep` stimulus is only a LOWER bound on elapsed time and flips
  the branch under CI load.
- Ledger: doc/plans/coverage/WIP_COVERAGE.md.

---

## Commit: unify_0_2_0 Phase 4 — testing (2026-12-31)

### Changes
- Latch audit fixes in `WriteQueueTest`:
  - `timeoutFlush` — fixed `Thread.sleep(400)` + single assert replaced with a
    poll of the volatile `saveCount` to a 5 s deadline: the flush runs on the
    scheduled-executor thread, a sleep is only a LOWER bound, and a single
    assert can outrun the timer under load.
  - `enqueueAndFlushBySize` — the `Thread.sleep(100)` "give flush a moment"
    removed: the size-triggered flush is synchronous (`enqueue` blocks until
    `doFlush` returns); the sleep was a misleading leftover.
