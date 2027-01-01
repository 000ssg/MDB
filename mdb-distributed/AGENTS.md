# mdb-distributed — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Multi-node deployment: master/remote topology with optimistic delta-push
commit (2PC option). `mdb-distributed/api` (cluster types), `core` (protocol,
`MasterChannel`, `RemoteFragmentStore`), `server` (`DistributedMdbServer`,
`RemoteNodeAcceptor`).

This aggregator owns the `doc/` tier for all three sub-modules.

## Module Invariants

- Coordination port is always `dataPort + 1`; data ports return error 99 for
  commands 20-29.
- Two-layer `_temp` defence: remote filters before push, master filters on
  receive.
- `StaticClusterConfig` validates: exactly one MASTER, unique node IDs, local
  node present in the list.
- Command coverage and C++ master limitations are tracked in
  [doc/COMPLIANCE.md](doc/COMPLIANCE.md); the protocol reference is
  [doc/DISTRIBUTED.md](../doc/DISTRIBUTED.md).
