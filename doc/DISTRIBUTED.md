# Distributed MDB

## Overview

MDB supports a single-master / multi-remote topology. One node acts as **MASTER** and holds the authoritative `_live` snapshot; all other nodes are **REMOTE** and push deltas to the master at commit time.

## Java Distributed Mode

### Starting the master

```java
DistributedConfig cfg = DistributedConfig.of(masterDesc, allNodes);
DistributedMdbServer master = new DistributedMdbServer(basePath, port, cfg);
master.start();
```

The master listens on `coordPort = port + 1` (via `RemoteNodeAcceptor`).

### Starting a remote

```java
DistributedConfig cfg = DistributedConfig.of(remoteDesc, allNodes);
DistributedMdbServer remote = new DistributedMdbServer(basePath, port, cfg);
remote.start(); // connects to master via MasterChannel
```

On commit, `RemoteFragmentStore.commitDelta` pushes the delta to the master's `coordPort`.

## C++ Distributed Master

The C++ `mdb-server` binary can now act as a master for Java remote nodes using the `--coord-port` flag.

### Starting the C++ master

```bash
./mdb-server --base /data/mdb --tcp-port 9000 --coord-port 9001 --no-shmem
```

Or with shmem:

```bash
./mdb-server --shmem /tmp/mdb_shmem --base /data/mdb --tcp-port 9000 --coord-port 9001
```

The `DistributedServer` binds on `coordPort` and accepts TCP connections from Java remote nodes.

### Wire Protocol

Identical to the Java `DistributedProtocol`:

```
Frame: [4 bytes BE int32: command] [4 bytes BE int32: payload length] [UTF-8 JSON payload]

Delta frames (following CMD_PUSH_DELTA frame):
  [4 bytes BE: fragment count]
  For each fragment:
    [4 bytes BE: JSON metadata length]
    [JSON: {"snapshot":"..","ns":"..","table":"..","col":"..","id":N,"sfrag":bool}]
    [4 bytes BE: fragment data length]
    [fragment bytes]
```

### Command IDs

| Constant | Value | Direction | Description |
|----------|-------|-----------|-------------|
| `CMD_PUSH_DELTA` | 20 | remote→master | Push a delta snapshot |
| `CMD_COMMIT_DISTRIBUTED` | 21 | master→remote | Commit result |
| `CMD_NODE_READY` | 26 | remote→master | Handshake request |
| `CMD_SYNC_SNAPSHOT` | 27 | master→remote | Current snapshot name |
| `CMD_HEARTBEAT` | 28 | both | Keepalive |
| `CMD_SYNC_NOTIFY` | 29 | master→remote | Notification of new snapshot |

### Limitations (v1)

- No `CMD_SYNC_NOTIFY` forwarding to other remotes (no-op on receipt).
- No vacuum broadcast from C++ master.
- No read-your-writes guarantee across nodes (reads are always local).

## Temporary Namespace in Distributed Mode

`_temp` fragments are never sent to the master. See [TEMPORARY_NAMESPACE.md](TEMPORARY_NAMESPACE.md) for full details.

Both Java (`RemoteFragmentStore`, `DeltaPushProtocol`) and C++ (`DistributedServer.applyDelta`, `TxManager.listTxFragments`) independently enforce this.
