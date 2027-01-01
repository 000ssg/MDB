# mdb-distributed/api — Public API

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 0](https://img.shields.io/badge/tests-0-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

Pure-Java interfaces, enums, and records that define the distributed layer's public contract.
No implementation logic; no dependency on `mdb-core` or lower layers.

## Types

| Type                  | Kind     | Description                                                  |
|-----------------------|----------|--------------------------------------------------------------|
| `NodeDescriptor`      | record   | Cluster node identity: nodeId, host, port, role, status      |
| `NodeRole`            | enum     | `MASTER` or `REMOTE`                                         |
| `NodeStatus`          | enum     | `UNKNOWN`, `CONNECTING`, `READY`, `DISCONNECTED`             |
| `ClusterConfig`       | class    | Immutable topology: local node + peer list                   |
| `CommitProtocol`      | enum     | `OPTIMISTIC_DELTA` (default) or `TWO_PHASE_COMMIT`           |
| `ConnectionMode`      | enum     | `SYNC` (blocking pushDelta) or `ASYNC` (fire-and-forget)     |
| `DistributedConfig`   | record   | Per-node runtime settings (heartbeat interval, timeouts, …)  |
| `RemoteCommitResult`  | class    | Result of a remote commit: success snapshot / conflict id / error message |
| `RemoteCommitException` | class  | Thrown by `RemoteFragmentStore` when the master rejects a commit |
| `NodeEvent`           | record   | Cluster event: nodeId + `NodeEventType` + timestamp          |
| `NodeEventType`       | enum     | `JOINED`, `LEFT`, `COMMIT`, `CONFLICT`, `VACUUM`             |

## RemoteCommitResult

Three factory methods cover all outcomes:

```java
RemoteCommitResult.success("_live_20240601")   // merged snapshot name
RemoteCommitResult.conflict(42L)               // conflicting fragment id
RemoteCommitResult.error("disk full")          // storage/network error
```

Callers should check `result.isSuccess()` before reading `result.mergedSnapshotName()`.

## ClusterConfig

```java
// Build a master config that knows about two remotes
ClusterConfig cfg = new ClusterConfig(
        new NodeDescriptor("master-1", "0.0.0.0", 9000, NodeRole.MASTER, NodeStatus.UNKNOWN),
        List.of(
            new NodeDescriptor("remote-1", "10.0.0.2", 9010, NodeRole.REMOTE, NodeStatus.UNKNOWN),
            new NodeDescriptor("remote-2", "10.0.0.3", 9020, NodeRole.REMOTE, NodeStatus.UNKNOWN)
        ),
        CommitProtocol.OPTIMISTIC_DELTA);

NodeDescriptor master = cfg.masterNode();    // the MASTER entry
NodeDescriptor local  = cfg.localNode();     // the entry matching this process
```
