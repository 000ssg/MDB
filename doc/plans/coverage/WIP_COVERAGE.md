# Coverage Ledger — unify_0_2_0

Append-only record of coverage baselines, floor ratchets, and pin tests.
The live floors are in root `build.gradle.kts` → `coverageFloors`; this
ledger explains WHY each floor is where it is. Per-module coverage policy
entries live in each module's `doc/REQUIREMENTS.md`.

Policy (mirrors lego-flow / PEX): per-module LINE floor, 80 % default; modules
measured below 80 % in the baseline get a ratcheted floor at the next lower
5 % step so they have room to climb. `native/` (C++ GoogleTest, built via
CMake outside both reactors), `mdb-demos` (demo apps), and integration/
benchmark-tagged tests are OUT of the Java floor (D-2). Missing exec data
hard-fails the gate. Tag-gated-only and contract-only modules are skipped
with a log line (a floor there would depend on a gated run). A
zero-headroom floor plus CI timing variance flips the gate — the fix is
pin tests, never lowering the floor.

## Baseline (unify_0_2_0, JDK 25, JaCoCo 0.8.14)

Measured: `./gradlew clean test -PenableCoverage=true jacocoTestReport
jacocoCoverageGate` (fresh run, 2026-12-31).

| module | line % | floor | note |
|--------|--------|-------|------|
| mdb-api | 50.00 | 50 | value-type builders/validation only; API surface |
| mdb-cache | 94.06 | 80 (default) | pin tests added (TTL seam) |
| mdb-compression | 77.36 | 75 | |
| mdb-core | 29.01 | 25 | biggest gap — test work target |
| mdb-distributed/core | 22.51 | 20 | server-side tests are tag-gated |
| mdb-distributed/server | 0/344 | — | tag-gated tests only; skipped in the normal run |
| mdb-ipc | 0/1054 | — | `@EnabledIfSystemProperty("mdb.integration")` only; skipped |
| mdb-jni | 0/65 | — | `@EnabledIfSystemProperty("mdb.integration")` only; skipped |
| mdb-server-java | 56.78 | 55 | |
| mdb-shmem | 70.18 | 70 | |
| mdb-stat/core | 47.11 | 45 | |
| mdb-tx | 43.12 | 40 | |
| sql/core | 55.13 | 55 | |
| sql/server | 8.11 | 5 | small module (37 lines); `RowIdEncoder` round-trips tested |
| mdb-demos | — | — | out of scope (demo apps) |
| **aggregate (11 in-scope modules)** | **52.7** | **50** | ratchet upward as module floors climb |

## Gate skip policy

| category | modules | behaviour |
|----------|---------|-----------|
| tag-gated-only | mdb-ipc, mdb-jni, mdb-distributed/server | every test is `@Tag("integration")` / `@Tag("benchmark")` or `@EnabledIfSystemProperty`-gated — none runs in the normal run; gate logs `SKIPPED — tag-gated tests only` and measures them in the gated run |
| contract-only | mdb-distributed/api, sql/api, mdb-stat/api | main code (interfaces/contracts) with zero in-module test classes → no exec file, no report; gate logs `SKIPPED — no in-module tests (contract-only module)` — a missing report WITH test results still hard-fails (exec wiring broken) |
| out of scope | mdb-demos | demo apps; excluded from instrumentation |

## Re-measurement (mdb-core climb, 2027-01-01)

mdb-core was the flagged "biggest gap — test work target" (29.01 %). 45
in-module tests added (27 → 72): `TypeValidatorTest` (13; fixed/variable
row validation against `ColumnDescriptor` constraints — null flags, min/max,
maxLength/pattern, maxBytes, fail-fast vs collect-all, the REFERENCE
integrity check incl. the dangling-reference arm, and the truncated-layout
defensive arms), `ColumnValueCodecRankTest` (11; rank computation with
nulls-last + sign-biased unsigned order, rank-prefix round-trips,
fixed/variable fragment re-encoding, `searchFixedIndexed` over all six
`FragmentSearchOp`s, `fixedValueSize` per type), `JsonTableDescriptorStoreTest`
(5; full-attribute JSON round-trip incl. REFERENCE/BYTE_ARRAY columns,
_live fallback, overwrite, corrupt-file), `ColumnDataManagerTest` (6;
fragment splitting/reassembly, missing-fragment skip, delete),
`DbScannerTest` (3), `SnapshotRegistryTest` (3), plus four new cases in
`DatabaseImplTest`/`FragmentRegistryTest` (dropSnapshot/dropDatabase with
data, the live `fragmentCount` accessor, `unregisterAll`).
Measured 29.01 % → 98.7 %; floor ratcheted 25 → 90 (next lower 5 % step).
Aggregate 52.7 % → 58.6 %; aggregate floor ratcheted 50 → 55.

The 7 remaining missed lines are defensive / dead arms: `TypeValidator`
(4 — the `validateReferences` catch arm, the `fixedValueSize` `default`
arm — only DECIMAL reaches it through the fixed path, and DECIMAL is
variable-size in practice — and a branch probe in the variable error
loop), `ColumnValueCodec` (1 — the `matchOp` `default`, unreachable: all
six `FragmentSearchOp` values have cases; note the negative-entry-length
guard in `addRankPrefixesVariable`'s value collection has no matching
guard in its output loop, so that arm is unreachable without an
`ArrayIndexOutOfBoundsException` — latent, not fixed in test work),
`JsonTableDescriptorStore` (2 — the `save` IOException arm, not
triggerable without forcing an I/O fault).

Latent gate defect found and fixed during the climb: the gate's failure
message used `String.format("%0f", ...)` in both failure branches —
`%0f` is an invalid format (width flag without width) and throws
`MissingFormatWidthException` exactly when the gate needs to report a
below-floor module, masking the real failure. Fixed to `%.0f` in
`build.gradle.kts` `jacocoCoverageGate`.

## Floor history

| date | module | old → new | reason |
|------|--------|-----------|--------|
| 2026-12-31 | (all) | — → baseline | initial baseline; 80 % default, below-80 % modules ratcheted to next lower 5 % step; aggregate 50 % over the 11 in-scope modules |
| 2027-01-01 | mdb-core | 25 → 90 | test work: 29.01 % → 98.7 % (45 in-module tests; see re-measurement section) |
| 2027-01-01 | (aggregate) | 50 → 55 | mdb-core climb lifted the aggregate to 58.6 % |

## Pin tests

Timing-flipping branches discovered by measurement; each pin test exercises
BOTH arms of the branch deterministically.

| branch | module | pin test | commit |
|--------|--------|----------|--------|
| TTL expiry (`clock.getAsLong() > entry.expireAt`, lazy read-time check in `FragmentReadCache.get()`) | mdb-cache | clock seam `FragmentReadCache.setClockForTesting` (`LongSupplier`); both arms pinned 1 ms on each side of the deadline: `ReadCacheTest.ttlNotExpiredAtDeadlineMinusOneMs` / `ttlExpiredAtDeadlinePlusOneMs`; the sleep-based `ttlEviction` remains as a real-time sanity check | Phase 3 commit |
| vacuum write-lock hold window (`elapsed >= 50` assert vs. a 100 ms hold — 50 % flip window under CI load) | mdb-server-java | `VacuumTest.concurrentVacuumAndWrite_vacuumCompletesFirst` hold raised 100 → 1000 ms so the wait budget outlasts the CI load regime | Phase 3 commit |

Timing-audit findings that needed NO pin (documented, compliant as-is):
`ServerComplianceTest.awaitShmem` = 5 s deadline polling + hard assert;
`JavaVsCppBenchmarkTest` gated by `mdb.integration`; `CrmBenchmarkTest`
gated by `@Tag("benchmark")` + `mdb.benchmark` (D-2 keeps them out of the
normal run). Phase 4 latch audit (all `Thread.sleep` sites): `ReadCacheTest.ttlEviction`
kept as real-time sanity (sleep is a LOWER bound > TTL; the branch itself is
pinned above); `VacuumTest` holds audited (one fixed in Phase 3, the other a
lower-bound assert on a lower-bound sleep); the `ServerComplianceTest` /
`JavaServerFunctionalTest` deadline polls and the TCP connects after the
synchronously-bound `start()` are compliant; `WriteQueueTest.timeoutFlush`
converted from a fixed sleep + single assert to a deadline poll (see that
module's Phase 4 REQUIREMENTS entry).
