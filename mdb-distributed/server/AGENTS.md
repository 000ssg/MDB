# mdb-distributed/server — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Distributed orchestrator: `DistributedMdbServer` (starts master or remote
mode), `RemoteNodeAcceptor` (master-side coordination server),
`NodeNetworkServer`, `TelemetryReporter`.

## Module Invariants

- The master listens on `coordPort = dataPort + 1` via `RemoteNodeAcceptor`.
- 2PC is fully implemented on the Java master; the C++ master reference is
  2PC v1 (no ACK tracking) — see
  [doc/COMPLIANCE.md](../doc/COMPLIANCE.md).
