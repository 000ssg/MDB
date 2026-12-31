# mdb-distributed/server — Server Entry Point

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 32](https://img.shields.io/badge/tests-32-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

Assembles the distributed node from its parts and selects the correct startup mode.

## Classes

| Class                  | Description                                                                |
|------------------------|----------------------------------------------------------------------------|
| `DistributedMdbServer` | Top-level orchestrator; implements `Closeable`                             |
| `NodeNetworkServer`    | Client-facing TCP server (same wire format as `JavaTcpServer`)             |
| `RemoteNodeAcceptor`   | Master-side TCP acceptor on the coordination port (data port + 1)         |
| `TelemetryReporter`    | Optional background thread that periodically logs cluster stats            |

## Startup Modes

`DistributedMdbServer.start()` branches on `ClusterConfig`:

```
config == null || config.allNodes().isEmpty()
    → STANDALONE: NodeNetworkServer only; no distributed overhead

config.localNode().role() == MASTER
    → NodeNetworkServer on :port (client connections)
    → RemoteNodeAcceptor on :port+1 (coordination connections)
    → MasterCoordinator wired to FileFragmentStore

config.localNode().role() == REMOTE
    → MasterChannel.connect() → handshake() to obtain master snapshot name
    → RemoteFragmentStore wrapping local FileFragmentStore
    → NodeNetworkServer on :port (client connections)
```

## Port Assignment

| Port         | Purpose                                              |
|--------------|------------------------------------------------------|
| `port`       | Client data connections (all roles)                  |
| `port + 1`   | Master coordination — remote nodes connect here only |

The coordination port uses the distributed frame format (4+4+JSON). The data port uses
the standard 512-byte shmem-slot format. They are never mixed.

## Usage

```java
// Standalone (no cluster config)
DistributedMdbServer srv = new DistributedMdbServer(Path.of("/data"), 9000, null);
srv.start();

// With stats
StatsRegistry stats = StatsRegistryFactory.create(StatsLevel.NODE);
DistributedMdbServer srv = new DistributedMdbServer(Path.of("/data"), 9000, cfg, stats);
srv.start();

// Shutdown
srv.close();
```

## Master Failure

Master failure is **fatal** for remote nodes. There is no automatic failover. Remotes whose
`MasterChannel` loses the connection will reject further `commitDelta` calls with a
`RemoteCommitException` until the master is restarted and the channel reconnects.
Read-only operations against the local fragment cache continue to succeed.
