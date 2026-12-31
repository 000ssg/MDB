# mdb-distributed — Distributed Extension

Optional distributed layer for MDB. Nodes run in two roles: one **master** owns the authoritative
fragment store; one or more **remotes** forward commits to the master and cache data locally.

> See [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) for component rationale and design decisions.

## Roles

| Role     | Fragment store | Accepts client connections | Accepts node connections |
|----------|----------------|----------------------------|--------------------------|
| MASTER   | authoritative  | yes (data port)            | yes (data port + 1)      |
| REMOTE   | local read cache | yes (own data port)      | no                       |
| STANDALONE | authoritative | yes (data port)           | no                       |

## Commit Protocols

| Mode                  | Description                                           |
|-----------------------|-------------------------------------------------------|
| `OPTIMISTIC_DELTA`    | Default. Remote pushes delta; master merges; first-wins conflict detection. |
| `TWO_PHASE_COMMIT`    | Master broadcasts PREPARE to all remotes, then COMMIT or ABORT. |

## Key Classes

| Class / Interface       | Module               | Description                                          |
|-------------------------|----------------------|------------------------------------------------------|
| `DistributedMdbServer`  | mdb-distributed/server | Top-level entry point; selects MASTER/REMOTE/STANDALONE startup |
| `MasterCoordinator`     | mdb-distributed/core | Accepts delta pushes; serialises merges; broadcasts notifications |
| `MasterChannel`         | mdb-distributed/core | Remote-side TCP connection to the master; heartbeat; pushDelta |
| `RemoteNodeAcceptor`    | mdb-distributed/core | Master-side acceptor loop on coordination port       |
| `RemoteNodeProxy`       | mdb-distributed/core | Master-side handle for one connected remote          |
| `RemoteFragmentStore`   | mdb-distributed/core | FragmentStore decorator on remotes; routes writes via MasterChannel |
| `DeltaPushProtocol`     | mdb-distributed/core | Binary delta frame serialisation / deserialisation   |
| `DistributedProtocol`   | mdb-distributed/core | Wire-frame helpers (4-byte cmd + 4-byte len + UTF-8 JSON) |
| `DistributedCommands`   | mdb-distributed/core | Command ID constants (20–29)                         |
| `ClusterConfig`         | mdb-distributed/api  | Immutable cluster topology description               |
| `NodeDescriptor`        | mdb-distributed/api  | Per-node identity: nodeId, host, port, role, status  |
| `RemoteCommitResult`    | mdb-distributed/api  | Outcome of a remote commit: success / conflict / error |
| `CommitProtocol`        | mdb-distributed/api  | Enum: `OPTIMISTIC_DELTA`, `TWO_PHASE_COMMIT`         |
| `NodeEventBus`          | mdb-distributed/api  | In-process cluster event publication                 |

## Wire Protocol

All inter-node frames use the **distributed framing format**:

```
[4 bytes BE: command id][4 bytes BE: payload length][payload bytes — UTF-8 JSON]
```

This is entirely separate from the 512-byte shmem slot format used on the data port.
The coordination port (`master data port + 1`) only ever carries distributed frames.

Delta payloads use a **binary delta format** after the header JSON frame:

```
[4 bytes: fragment count]
  for each fragment:
    [4 bytes: meta JSON length][meta JSON bytes]
    [4 bytes: data length][data bytes]
```

## Quick Start

```java
// Master node
ClusterConfig cfg = ClusterConfig.master("master-1", "0.0.0.0", 9000,
        List.of(new NodeDescriptor("remote-1", "host-b", 9010, NodeRole.REMOTE, NodeStatus.UNKNOWN)));
DistributedMdbServer master = new DistributedMdbServer(Path.of("/data/mdb"), 9000, cfg);
master.start();
// Listens for client connections on :9000 and remote nodes on :9001

// Remote node
ClusterConfig remoteCfg = ClusterConfig.remote("remote-1", "0.0.0.0", 9010,
        new NodeDescriptor("master-1", "host-a", 9000, NodeRole.MASTER, NodeStatus.UNKNOWN));
DistributedMdbServer remote = new DistributedMdbServer(Path.of("/data/mdb"), 9010, remoteCfg);
remote.start();
// Connects coordination to master:9001; serves clients on :9010
```

## Test Run Policy

The cluster suite in `server/` is `@Tag("integration")` — excluded from the
normal run in BOTH build systems (same test set, same gate). Gated run
(pure Java, in-process cluster — no native build needed):

```bash
mvn test -Pintegration -pl mdb-distributed/server
./gradlew :mdb-distributed-server:test -PincludeIntegration=true
```

`CppMasterInteropTest` (Java remote ↔ C++ master) additionally requires a
native build and `-Dmdb.integration=true` — it is excluded from the gated
cluster run as well.

## Module Layout

```
mdb-distributed/
  api/    — interfaces, enums, records (NodeDescriptor, ClusterConfig, RemoteCommitResult …)
  core/   — protocol, MasterCoordinator, MasterChannel, DeltaPushProtocol, RemoteFragmentStore
  server/ — DistributedMdbServer entry point, NodeNetworkServer, RemoteNodeAcceptor
  doc/    — architecture and requirements
```
