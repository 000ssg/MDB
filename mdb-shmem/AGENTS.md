# mdb-shmem — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Shared memory wire protocol: `ShmemLayout` (byte-offset constants) and
`CommandSlot` (ByteBuffer slot encoder/decoder).

## Module Invariants

- **`ShmemLayout.java` and `native/include/shmem_layout.h` must remain identical.**
  Any change to slot offsets, field sizes, or the magic value updates both files
  in the same commit (root AGENTS.md → Critical Layout Constraint).
- `ShmemLayoutTest` is the canonical guard — it pins every constant.
- Constants-only + codec; no I/O, no process management.
