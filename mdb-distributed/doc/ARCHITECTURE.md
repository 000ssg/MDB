# mdb-distributed — Architecture

## Purpose

`mdb-distributed` extends MDB with a multi-node deployment model. The design is a master/remote
asymmetric topology:
- **Master**: single authoritative node. Receives delta pushes from all remote nodes, merges them,
  and notifies remotes of the resulting merged snapshot name.
- **Remote**: one or more nodes. Reads are served locally; writes produce a tx snapshot that is
  pushed to master on commit.

## Component Overview

```
mdb-distributed/
  api/    — NodeDescriptor, ClusterConfig, RemoteCommitResult, CommitProtocol, enums
  core/   — DistributedProtocol, DeltaPushProtocol, MasterCoordinator, MasterChannel
            RemoteNodeProxy, RemoteNodeAcceptor, RemoteFragmentStore, NodeEventBus
  server/ — DistributedMdbServer, NodeNetworkServer, RemoteNodeAcceptor, TelemetryReporter
```

## Module Dependencies

```mermaid
graph TD
  S[mdb-distributed/server] --> C[mdb-distributed/core]
  S --> A[mdb-distributed/api]
  C --> A
  C --> MCORE[mdb-core]
  C --> MSTAT[mdb-stat/api]
  A --> MAPI[mdb-api]
```

## Port Layout

```
master host
  :port     ← client connections (512-byte shmem-slot format)
  :port+1   ← coordination port (distributed frame format, remote nodes only)

remote host
  :port     ← client connections (512-byte shmem-slot format)
              (writes forwarded to master via coordination connection)
```

## Wire Formats

### Distributed Frame (coordination port)

```
[4 bytes BE: command id][4 bytes BE: payload length][payload: UTF-8 JSON]
```

### Binary Delta (appended after CMD_PUSH_DELTA header frame)

```
[4 bytes: fragment count]
  per fragment:
    [4 bytes: meta JSON len][meta JSON]
    [4 bytes: data len][data bytes]
```

The shmem slot format (512 bytes, base commands 0–16) is used only on the data port and is
unrelated to the distributed protocol.

---

## Sequence Diagrams

### 1. Normal Optimistic Commit (OPTIMISTIC_DELTA)

```mermaid
sequenceDiagram
    participant RC as Remote Client
    participant RN as Remote Node
    participant MC as Master (MasterCoordinator)
    participant RN2 as Other Remote

    RC->>RN: write (local fragment store)
    RN->>MC: CMD_PUSH_DELTA (binary delta + header JSON)
    MC->>MC: commitDelta (hash-based conflict check, first-wins)
    MC-->>RN: CMD_COMMIT_DISTRIBUTED {success:true, mergedSnapshotName}
    MC->>RN2: CMD_SYNC_NOTIFY {mergedSnapshotName}
    RN-->>RC: commit OK
```

### 2. Conflict Rejection (Two Remotes, One Loses)

```mermaid
sequenceDiagram
    participant RN1 as Remote-1
    participant MC as Master (MasterCoordinator)
    participant RN2 as Remote-2

    RN1->>MC: CMD_PUSH_DELTA (targets snapshot S1)
    RN2->>MC: CMD_PUSH_DELTA (targets snapshot S1)
    Note over MC: RN1 arrives first — lock acquired
    MC->>MC: commitDelta OK → snapshot S2
    MC-->>RN1: CMD_COMMIT_DISTRIBUTED {success:true}
    MC->>RN2: CMD_SYNC_NOTIFY {mergedSnapshotName:S2}
    Note over MC: RN2 lock acquired — S1 no longer current
    MC->>MC: commitDelta → ConflictException
    MC-->>RN2: CMD_COMMIT_DISTRIBUTED {success:false, conflictFragmentId}
    RN2->>RN2: rollback / retry
```

### 3. Two-Phase Commit (TWO_PHASE_COMMIT protocol)

```mermaid
sequenceDiagram
    participant RC as Client
    participant MC as Master
    participant RN1 as Remote-1
    participant RN2 as Remote-2

    RC->>MC: begin distributed TX
    MC->>RN1: CMD_PREPARE_TX {txId, delta}
    MC->>RN2: CMD_PREPARE_TX {txId, delta}
    RN1-->>MC: PREPARE_ACK {txId, ok:true}
    RN2-->>MC: PREPARE_ACK {txId, ok:true}
    Note over MC: all prepared — proceed to commit
    MC->>RN1: CMD_COMMIT_PREPARED {txId}
    MC->>RN2: CMD_COMMIT_PREPARED {txId}
    RN1-->>MC: COMMIT_ACK {txId}
    RN2-->>MC: COMMIT_ACK {txId}
    MC-->>RC: TX committed

    alt any PREPARE_ACK fails
        MC->>RN1: CMD_ABORT_PREPARED {txId}
        MC->>RN2: CMD_ABORT_PREPARED {txId}
        MC-->>RC: TX aborted
    end
```

### 4. Vacuum Notify (Master Vacuums, Notifies All Remotes)

```mermaid
sequenceDiagram
    participant OP as Operator / Scheduler
    participant MC as Master (MasterCoordinator)
    participant RN1 as Remote-1
    participant RN2 as Remote-2

    OP->>MC: vacuum(snapshotName)
    MC->>MC: FileFragmentStore.vacuum() — compacts fragments, builds remapping
    MC->>RN1: CMD_VACUUM_NOTIFY {snapshotName, remapping: {oldId→newId, …}}
    MC->>RN2: CMD_VACUUM_NOTIFY {snapshotName, remapping: {oldId→newId, …}}
    RN1->>RN1: apply remapping to local fragment cache
    RN2->>RN2: apply remapping to local fragment cache
```

### 5. Remote Startup (Handshake)

```mermaid
sequenceDiagram
    participant RN as Remote Node (DistributedMdbServer)
    participant CH as MasterChannel
    participant MC as Master (RemoteNodeAcceptor)

    RN->>CH: connect() with exponential back-off
    CH->>MC: TCP connect to masterHost:(dataPort+1)
    CH->>MC: CMD_NODE_READY {nodeId, localSnapshot}
    MC->>MC: register RemoteNodeProxy; resolve snapshot delta
    MC-->>CH: CMD_SYNC_SNAPSHOT {currentSnapshot}
    CH-->>RN: handshake() returns master snapshot name
    Note over RN: optionally fetch missing fragments
    RN->>RN: start NodeNetworkServer — READY for clients
    loop every 30 s
        CH->>MC: CMD_HEARTBEAT {nodeId}
    end
```

### 6. Master Failure (Remote Commit Attempt Returns Error)

```mermaid
sequenceDiagram
    participant RC as Remote Client
    participant RN as Remote Node
    participant CH as MasterChannel
    participant MC as Master (down)

    RC->>RN: write
    RN->>CH: pushDelta(txDir, "_live")
    CH->>MC: CMD_PUSH_DELTA — TCP send
    MC--xCH: connection refused / broken pipe
    CH-->>RN: IOException
    RN-->>RC: RemoteCommitException ("master unavailable")
    Note over RN: read-only ops against local cache still succeed
    Note over RN: writes blocked until master recovers
```

---

## Conflict Detection

Conflict detection reuses `FileFragmentStore.commitDelta`, which performs a hash-based
snapshot comparison. The first delta that successfully merges wins; any subsequent delta
targeting the same base snapshot finds the snapshot no longer current and is rejected
with a `ConflictException`. This is an **optimistic first-wins** strategy — no locks
are held across the network round trip; locking is only held during the in-process merge.

## Stats Integration

```
MasterCoordinator
  └── StatsRegistry.nodeStats(originNodeId).deltasPushed()       // per successful push
  └── StatsRegistry.nodeStats(originNodeId).txCommitted()        // per committed tx
  └── StatsRegistry.nodeStats(originNodeId).conflictsRejected()  // per conflict
```

A `NoOpStatsRegistry` is the default; pass `StatsRegistryFactory.create(StatsLevel.NODE)`
to enable live counters with zero changes to the distributed code paths.

## Commit Flow (Remote → Master)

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

## Temporary Namespace Defence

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

## Known Limitation

Two-layer exclusion of `_temp` fragments from distributed commit:
1. `RemoteFragmentStore.commitDelta()` skips files under `_temp/` before the push.
2. `DeltaPushProtocol.readDelta()` on the master side skips `_temp` namespace frames on receive.

## Test Suites

Tests in `mdb-distributed/core/src/test/java/ssg/mdb/distributed/`:
- `NodeEventBusTest` — subscribe, publish, unsubscribe, multi-listener, exception isolation
- `StaticClusterConfigTest` — valid config, no-master, two-masters, duplicate IDs, local-not-in-list, delegation

Tests in `mdb-distributed/server/src/test/java/ssg/mdb/distributed/`:
- `DistributedBasicTest` — insert+commit, read-before-commit, multiple commits, rollback, standalone master
- `DistributedConflictTest` — concurrent commit conflict, delta-chain ordering
- `DistributedClusterTest` — multi-remote, cluster-wide reads
- `DistributedConcurrentTest` — concurrent delta pushes
- `DistributedVacuumTest` — remote vacuum, master vacuum
- `DistributedTwoPCTest` — 2PC protocol commit and abort
- `MasterFailureTest` — remote behaviour when master temporarily unavailable
- `RemoteStartupTest` — node ready handshake, startup ordering
- `TemporaryNamespaceDistributedTest` — _temp not on master after commit
- `CppMasterInteropTest` (disabled/integration): Java remote ↔ C++ master
