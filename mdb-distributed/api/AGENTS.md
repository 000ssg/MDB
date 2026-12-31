# mdb-distributed/api — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Cluster types and value types: `NodeDescriptor`, `NodeRole`, `NodeStatus`,
`DistributedConfig`, `ClusterConfig`, `CommitProtocol`, `ConnectionMode`,
`NodeEvent`/`NodeEventType`, `RemoteCommitResult`.

## Module Invariants

- Value types and enums only; no I/O.
- `CommitProtocol` is fixed: `OPTIMISTIC_DELTA`, `TWO_PHASE_COMMIT`
  (`GOSSIP` connection mode is future-only).
