# Documentation Principles

A reusable, project-agnostic set of documentation principles, distilled from a
multi-week effort where stale counts, duplicated facts, and run-by-run narratives
in "current state" docs caused repeated re-derivation and doc drift.

Use it as:

- the **unifying basis** for documentation in the MDB project, and
- the **checklist** every new module in the project must follow.

The invariant underneath all of it: **no fact has two homes, and no stale number
can outlive the change that made it stale.**

## 1. Core principles

1. **One document, one volatility tier.** Every document occupies exactly one
   tier (current-state / strategic / history). A fact is written where its tier
   lives, nowhere else.
2. **Current state and history are different documents.** "What is true now"
   docs are rewritten in place; "what happened" docs are append-only. Mixing
   the two is the single largest source of drift.
3. **Every volatile fact has exactly one home.** Numbers that change with a
   commit (test counts, suite splits, versions) live in ONE place — a versioned
   badge (e.g. a `Tests-N` shield) in the README. Every other mention is a
   *pointer* to that home.
4. **Design decisions are not volatile.** A decision and its distilled rationale
   (mechanism + invariant) live in the architecture doc and are updated in place
   when the decision changes. They are never narrated per run.
5. **Pointers, not duplication.** One home + a pointer beats a copy. A copy
   *will* diverge; a pointer cannot.
6. **Docs are verified against code, not against each other.** Agreement between
   two docs is not proof. Claims (named classes, counts, invariants) are checked
   against the code and fresh measurements.
7. **The alias file is a link, never a copy.** Tool-specific entry points
   (e.g. `CLAUDE.md`) must be a symlink to the canonical doc (`AGENTS.md`). A
   copied file silently diverges from the canonical one.

## 2. The document tiers

| Document | Tier | Holds | Never holds |
|----------|------|-------|-------------|
| `README.md` | current state (may depend on commit) | overview, features, quick start, badge block; a versioned badge (Tests-N) is **the home of the count** | historical narrative, dates, "as of", branch references |
| `AGENTS.md` (agent-facing notes) | strategic + important tactical | purpose, key interfaces, package breakdown, module-specific conventions/invariants, test *patterns*, budget *policy*, 1–2 line tactical implications of recent fixes **with a pointer** | test counts (total or per-suite), CI run IDs, per-run narratives, dates, iteration stories |
| `doc/ARCHITECTURE.md` | current state (distilled) | design decisions + distilled rationale (mechanism + invariant); measurement evidence in distilled form (decision + headline numbers + pointer to the per-run table) | run-by-run narrative, run IDs, dates |
| `doc/COMPLIANCE.md` | current state (distilled) | spec compliance matrix (spec section → status → test ref) | narrative |
| `doc/REQUIREMENTS.md` | history (append-only) | per-commit entries, run numbers, iteration sequences, the "why it took N iterations" record | — (current-state rules do not apply; entries are never rewritten) |

Tier notes:

- **Volatile** = changes with a commit without a design change (a test count, a
  CI outcome, a suite split). Volatile facts live in exactly one place (the
  badge); everything else points at it.
- **Measurements** (e.g. evaluation numbers) are *evidence for a decision*:
  the decision + headline numbers go in the architecture doc, the per-run table
  stays in the planning document or REQUIREMENTS, and the tactical doc carries
  decision + pointer ("the measurements are in doc/ARCHITECTURE.md, …").
- The append-only REQUIREMENTS file is the **only** place run IDs, dates, and
  iteration stories belong.

## 3. Ownership

- A change to a submodule updates **that submodule's** `doc/REQUIREMENTS.md`,
  scoped to what *that module* changed. A commit touching several modules appends
  an entry to **each** affected module's file.
- The root `doc/REQUIREMENTS.md` entry for a commit carries a one-line summary +
  REFERENCES to the per-module entries, and detailed information only when the
  change is GLOBAL (build system, CI pipeline, cross-module behavior, new module).
- Category/parent directories that only group modules carry no docs of their
  own; the leaf modules own the entries.
- Every current-state doc (README / ARCHITECTURE / COMPLIANCE) describes the
  CURRENT state only — no dates, no "as of", no "moved from X", no run narrative.

## 4. Formatting

- **Diagrams**: Mermaid (or plain text) — never ASCII art.
- **Render safety**: quote Mermaid node labels containing special characters
  (`:`, `(`, `)`) — `N["label: with colon"]`; `<br/>` and `<small>` are valid.
- **Badges**: the README carries a standard badge block (language, build system,
  license, Tests-N, version); the Tests shield is updated whenever the count
  changes.
- **Alias files**: `CLAUDE.md -> AGENTS.md` symlinks, one per module, so every
  doc has a single canonical body.

## 5. New-module checklist

A new module is non-compliant until every item is present:

- [ ] `README.md` — overview, features, quick start, badge block (incl. Tests shield)
- [ ] `AGENTS.md` — pointer header to the root guide; purpose, key interfaces, package breakdown, module-specific conventions; no volatile content
- [ ] `CLAUDE.md` — symlink to `AGENTS.md`
- [ ] `doc/ARCHITECTURE.md` — purpose, Mermaid diagram(s), design decisions with rationale
- [ ] `doc/COMPLIANCE.md` — spec compliance matrix (if the module implements a spec)
- [ ] `doc/REQUIREMENTS.md` — first entry recording the module's creation
- [ ] parent module list updated; a root `doc/REQUIREMENTS.md` entry (new module = global change)
- [ ] build registration in every build system the project uses (dual-build projects: both)
- [ ] test dependencies declared if the module has tests

## 6. Verification discipline (docs as tests)

Docs are re-verified against the code in three passes:

1. **Structural** — every named class / test / package in a doc exists in the
   code (scripted: extract backticked identifiers, grep the source tree).
2. **Numerical** — badges and recorded counts match a FRESH test run (never
   memory, never a prior run's XML).
3. **Semantic** — stated conventions/invariants match what the code actually
   does (per-module manual review).

Rules:

- Round-trip agreement (doc A says X, doc B says X) is **not** proof — verify
  against the code.
- A stale finding is fixed **and recorded** in REQUIREMENTS.md (a doc fix is a
  change like any other).
- Verification output is a claim-vs-reality diff so it is reproducible.
- External findings (from another tool, agent, or an earlier session) are
  **hypotheses**: re-derive before applying; never cite a document number
  without opening it.

## 7. Anti-patterns (from hard-won lessons)

| Anti-pattern | Why it fails | Fix |
|---|---|---|
| Counts in prose | stale within days of the commit that set them | one versioned badge as the home; pointers everywhere else |
| Run narrative in current-state docs | current-state docs silently become history | narrative → append-only REQUIREMENTS only |
| Copied alias files | silent divergence from the canonical doc | symlinks |
| Duplicate facts across files | two homes = eventual divergence | one home + pointer |
| Unverified external claims | "the docs say" is not evidence; fixes cycled on fabricated citations | evidence gate: spec text + reference implementation + live capture; measurements need a reproducible harness |
| Volatile info in tactical docs | re-educates every reader about last week's CI run | 1–2 line tactical implication + pointer to ARCHITECTURE.md / REQUIREMENTS.md |

## Appendix — MDB instantiation

- Root [AGENTS.md](../AGENTS.md) — the tier table is codified in its
  "Documentation Scoping" section.
- Test-pattern content (latch discipline, integration/benchmark tag policy)
  lives in the root `AGENTS.md` "Testing" section; MDB has no separate
  patterns file because the integration/benchmark tag gates are the main
  pattern and they are project-wide.
- The per-module `AGENTS.md` files carry module-specific strategic/tactical
  detail only; per-module `doc/REQUIREMENTS.md` files are the append-only
  histories. Aggregator modules (`sql`, `mdb-stat`, `mdb-distributed`) own
  the `doc/` tier for their nested sub-modules.
