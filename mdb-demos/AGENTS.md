# mdb-demos — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Usage examples (demo apps) showing end-to-end MDB usage. Demo scope: built and
tested in the reactor, but excluded from coverage and publishing.

## Module Invariants

- Demo apps only — no production code.
- Excluded from the coverage gate and from `mvn deploy` / Gradle publish
  (non-published module).
