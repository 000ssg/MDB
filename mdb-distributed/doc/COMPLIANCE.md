# mdb-distributed — Distributed Protocol Compliance

The authoritative specification of the inter-node protocol is
[doc/DISTRIBUTED.md](../../doc/DISTRIBUTED.md) (protocol reference: commands
20-29, wire format, 2PC flows). Implementation side: Java master/remote in this
module; C++ master in `native/` (`DistributedServer`, in-repo reference).

## Command Coverage (20-29)

| Command | Java remote | Java master | C++ master | Test ref |
|---------|-------------|-------------|------------|----------|
| 20 CMD_PUSH_DELTA | ✓ | ✓ (merge) | ✓ | DistributedBasicTest, CppMasterInteropTest |
| 21 CMD_COMMIT_DISTRIBUTED | ✓ (result) | ✓ (response) | ✓ | DistributedConflictTest |
| 22 CMD_PREPARE_TX | ✓ (ACK) | ✓ (broadcast) | ✓ (v1) | DistributedTwoPCTest |
| 23 CMD_COMMIT_PREPARED | ✓ (ACK) | ✓ (broadcast) | ✓ (v1) | DistributedTwoPCTest |
| 24 CMD_ABORT_PREPARED | ✓ (ACK) | ✓ (broadcast) | ✓ (v1) | DistributedTwoPCTest |
| 25 CMD_VACUUM_NOTIFY | ✓ (remap) | ✓ (broadcast) | ✗ (no-op stub) | DistributedVacuumTest |
| 26 CMD_NODE_READY | ✓ (send) | ✓ (register) | ✓ | RemoteStartupTest, CppMasterInteropTest |
| 27 CMD_SYNC_SNAPSHOT | ✓ (receive) | ✓ (reply) | ✓ | RemoteStartupTest |
| 28 CMD_HEARTBEAT | ✓ (30 s) | ✓ | ✓ | MasterFailureTest |
| 29 CMD_SYNC_NOTIFY | ✓ (apply) | ✓ (broadcast) | ✗ (no-op on receipt) | DistributedClusterTest |

The C++ master is **2PC v1**: no timeout, no per-remote ACK tracking, and no
sync-notify forwarding — see the C++ master limitations table in
[doc/DISTRIBUTED.md](../../doc/DISTRIBUTED.md).

## Temporary Namespace Defence

Two-layer exclusion of `_temp` fragments from the delta push:

| Layer | Mechanism | Test ref |
|-------|-----------|----------|
| Remote (before push) | `RemoteFragmentStore.commitDelta()` skips `_temp/` files | TemporaryNamespaceDistributedTest |
| Master (on receive) | `DeltaPushProtocol.readDelta()` skips `_temp` frames | C++: TxManagerTempTest; Java: covered by the same delta path |

## Run Policy

Java↔C++ interop tests (`CppMasterInteropTest`) are tag-gated
(`@EnabledIfSystemProperty("mdb.integration")`) and require a built
`native/build/mdb-server`; the pure-Java distributed suites run in the normal
suite.
