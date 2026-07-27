# mdb-distributed — Architecture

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
