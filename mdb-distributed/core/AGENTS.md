# mdb-distributed/core — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Distributed protocol and cluster config: `DeltaPushProtocol` (binary wire
codec), `DistributedProtocol` constants, `MasterChannel` (persistent TCP
client to the master's coordination port), `RemoteFragmentStore`,
`MasterCoordinator`, `StaticClusterConfig`, `NodeEventBus`.

## Module Invariants

- `MasterChannel.pushDelta()` is synchronized — the channel is a single
  remote→master connection.
- The binary delta format (fragment count → per-fragment meta JSON + data) is
  fixed in [doc/DISTRIBUTED.md](../../../doc/DISTRIBUTED.md) → Wire Protocol;
  change both sides in the same commit.
- `RemoteFragmentStore.commitDelta()` filters `_temp` before the push
  (first layer of the two-layer defence).
