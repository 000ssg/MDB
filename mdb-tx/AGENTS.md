# mdb-tx — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Optimistic-concurrency transaction manager over any `FragmentStore`: snapshot
isolation, version-based conflict detection, nested transactions, structured
commit validation, type validation, `_temp` exclusion.

## Key Classes

| Class | Role |
|-------|------|
| `TransactionManagerImpl` | Full implementation; commit runs the 8-step sequence in [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) |
| `TransactionalFragmentStore` | Per-call decorator routing reads/writes through the active tx |
| `ConflictDetector` / `DefaultConflictDetector` | Content-based conflict extension point |
| `PartialFragmentComposer` | Multi-fragment partial views for structured fragments |

## Module Invariants

- `TransactionalFragmentStore` is **not thread-safe by design** — one instance
  per thread.
- The commit step order in doc/ARCHITECTURE.md → Commit Steps is normative:
  flush → nested check → version check → structured validation → type
  validation → content check → merge → cleanup.
- `_temp` fragments never reach live storage; they are cleaned up at tx end.
