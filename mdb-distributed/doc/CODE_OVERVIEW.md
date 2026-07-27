# mdb-distributed — Code Overview

See also: [Top-level overview](../docs/CODE_OVERVIEW.md)

## Purpose

`mdb-distributed` extends MDB with a multi-node deployment model. The design is a master/remote
asymmetric topology:
- **Master**: single authoritative node. Receives delta pushes from all remote nodes, merges them,
  and notifies remotes of the resulting merged snapshot name.
- **Remote**: one or more nodes. Reads are served locally; writes produce a tx snapshot that is
  pushed to master on commit.

## Sub-modules

### mdb-distributed/api (interfaces and value types)

| Type | Role |
|------|------|
| `NodeDescriptor` | Immutable: nodeId, host, port, role (MASTER/REMOTE), status |
| `NodeRole` | Enum: MASTER, REMOTE |
| `NodeStatus` | Enum: STARTING, READY, DEGRADED, OFFLINE |
| `DistributedConfig` | Record implementing `ClusterConfig`; localNode + allNodes list |
| `ClusterConfig` | Interface: localNode, allNodes, commitProtocol, connectionMode |
| `CommitProtocol` | Enum: OPTIMISTIC_DELTA, TWO_PHASE_COMMIT |
| `ConnectionMode` | Enum: DIRECT (static config), GOSSIP (future) |
| `NodeEvent` | Record: timestamp, nodeId, eventType |
| `NodeEventType` | Enum: JOINED, LEFT, COMMIT, CONFLICT, VACUUM, HEARTBEAT |
| `RemoteCommitResult` | Commit response carrying merged snapshot name |
| `RemoteCommitException` | Thrown when master rejects or fails a delta push |

### mdb-distributed/core (protocol and cluster config)

| Type | Role |
|------|------|
| `StaticClusterConfig` | Validates `DistributedConfig`: exactly 1 MASTER, unique IDs, local node present |
| `NodeEventBus` | In-process pub/sub; `subscribe(Consumer)` / `unsubscribe(Consumer)` / `publish(event)` |
| `MasterChannel` | Persistent TCP client from remote to master's coordPort; synchronized `pushDelta()` |
| `RemoteFragmentStore` | `FragmentStore` for remote nodes; delegates saves to local dir; `commitDelta()` filters `_temp`, pushes to master |
| `DeltaPushProtocol` | Wire codec for CMD_PUSH_DELTA: writes/reads fragment entries as binary frames |
| `DistributedProtocol` | Constants: command codes and response codes for the distributed wire protocol |
| `DistributedCommands` | Command builders |
| `DistributedTxHandler` | Routes COMMIT_TX through the distributed commit path |
| `MasterCoordinator` | Master-side handler: receives pushes, merges, notifies |

### mdb-distributed/server (orchestrator)

| Type | Role |
|------|------|
| `DistributedMdbServer` | Top-level: starts either master (with `RemoteNodeAcceptor`) or remote (with `MasterChannel`) |
| `DistributedServerConfig` | Configuration record for the server |
| `NodeNetworkServer` | Underlying TCP server for node-to-node communication |
| `RemoteNodeAcceptor` | Master-side: listens on coordPort (dataPort+1); handles CMD_NODE_READY / PUSH_DELTA |
| `TelemetryReporter` | Periodic heartbeat and stats reporting to master |

## Commit Flow (Remote → Master)

```
remote.commitDelta(txSnapshot, targetSnapshot)
  1. List all files in txSnapshot directory
  2. Filter out _temp/ namespace files (first defence)
  3. Open persistent TCP connection to master coordPort (= dataPort + 1)
  4. Send CMD_PUSH_DELTA with list of fragments
  5. Master receives, filters _temp again (second defence), merges into targetSnapshot
  6. Master responds with merged snapshot name
  7. Remote returns merged snapshot name
```

## Temporary Namespace Defence

Two-layer exclusion of `_temp` fragments from distributed commit:
1. `RemoteFragmentStore.commitDelta()` skips files under `_temp/` before the push.
2. `DeltaPushProtocol.readDelta()` on the master side skips `_temp` namespace frames on receive.

## Known Limitation

The coordination port is hard-coded as `dataPort + 1`. It cannot be overridden, making it
impossible to run a master and remote on the same host with custom port mappings. **Proposal**:
add an explicit `coordPort` to `NodeDescriptor` or `DistributedServerConfig`.

## Tests

Tests in `mdb-distributed/core/src/test/java/ssg/mdb/distributed/`:
- `NodeEventBusTest` — 6 tests: subscribe, publish, unsubscribe, multi-listener, exception isolation
- `StaticClusterConfigTest` — 6 tests: valid config, no-master, two-masters, duplicate IDs, local-not-in-list, delegation

Tests in `mdb-distributed/server/src/test/java/ssg/mdb/distributed/`:
- `DistributedBasicTest` — 5 tests: insert+commit, read-before-commit, multiple commits, rollback, standalone master
- `DistributedConflictTest` — 4 tests: concurrent commit conflict, delta-chain ordering
- `DistributedClusterTest` — 3 tests: multi-remote, cluster-wide reads
- `DistributedConcurrentTest` — 1 test: concurrent delta pushes
- `DistributedVacuumTest` — 3 tests: remote vacuum, master vacuum
- `DistributedTwoPCTest` — 3 tests: 2PC protocol commit and abort
- `MasterFailureTest` — 3 tests: remote behaviour when master temporarily unavailable
- `RemoteStartupTest` — 3 tests: node ready handshake, startup ordering
- `TemporaryNamespaceDistributedTest` — 1 test: _temp not on master after commit
- `CppMasterInteropTest` — 2 tests (disabled/integration): Java remote ↔ C++ master
