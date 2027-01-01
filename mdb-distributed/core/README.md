# mdb-distributed/core — Protocol and Coordination

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 14](https://img.shields.io/badge/tests-14-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

Implementation of the distributed protocol: wire framing, delta serialisation, master-side
coordination, and remote-side channel management.

## Key Classes

| Class                  | Description                                                                 |
|------------------------|-----------------------------------------------------------------------------|
| `DistributedCommands`  | Command ID constants (20–29); see table below                               |
| `DistributedProtocol`  | Low-level frame I/O: `writeFrame`, `readFrame`, JSON helpers                |
| `DeltaPushProtocol`    | Binary delta serialisation: `writeDelta` / `readDelta`                      |
| `MasterCoordinator`    | Master-side: serialises delta merges, broadcasts `CMD_SYNC_NOTIFY`          |
| `MasterChannel`        | Remote-side: persistent TCP client to coordination port; heartbeat thread   |
| `RemoteNodeAcceptor`   | Master-side TCP acceptor on coordination port; spawns per-connection threads |
| `RemoteNodeProxy`      | Master-side handle for one connected remote; sends notifications             |
| `RemoteFragmentStore`  | `FragmentStore` decorator on remotes; routes `commitDelta` via `MasterChannel` |
| `NodeEventBus`         | In-process pub/sub for cluster lifecycle events                             |

## Command IDs

| Constant                | ID | Direction        | Description                                      |
|-------------------------|----|------------------|--------------------------------------------------|
| `CMD_PUSH_DELTA`        | 20 | remote → master  | Delta snapshot for merging                       |
| `CMD_COMMIT_DISTRIBUTED`| 21 | master → remote  | Merge result (success or conflict)               |
| `CMD_PREPARE_TX`        | 22 | master → remotes | 2PC: prepare phase broadcast                     |
| `CMD_COMMIT_PREPARED`   | 23 | master → remotes | 2PC: commit phase broadcast                      |
| `CMD_ABORT_PREPARED`    | 24 | master → remotes | 2PC: abort phase broadcast                       |
| `CMD_VACUUM_NOTIFY`     | 25 | master → remotes | Post-vacuum fragment ID remapping                |
| `CMD_NODE_READY`        | 26 | remote → master  | Handshake: remote announces itself               |
| `CMD_SYNC_SNAPSHOT`     | 27 | master → remote  | Handshake reply: current snapshot name           |
| `CMD_HEARTBEAT`         | 28 | bidirectional    | Keep-alive ping                                  |
| `CMD_SYNC_NOTIFY`       | 29 | master → remotes | Unsolicited peer-commit notification             |

## Wire Frame Format

```
[4 bytes BE: command id]
[4 bytes BE: payload length in bytes]
[payload: UTF-8 JSON string]
```

For delta pushes the JSON header frame is immediately followed by binary delta frames:

```
[4 bytes: fragment count]
  per fragment:
    [4 bytes: meta JSON length][meta JSON bytes]
    [4 bytes: data length][data bytes]
```

## MasterCoordinator Threading

`handlePushDelta` is `synchronized` on the coordinator instance. Two concurrent delta
pushes from different remotes touching overlapping fragments are serialised; the second
one that arrives is evaluated against the already-merged state and rejected if its base
snapshot no longer matches (optimistic first-wins).

## MasterChannel

- Connects to `masterHost:masterCoordPort` with exponential back-off (100 ms → 5 s, 30 s deadline).
- Sends `CMD_HEARTBEAT` every 30 seconds from a daemon thread.
- `pushDelta` is `synchronized`; unsolicited `CMD_SYNC_NOTIFY` and `CMD_HEARTBEAT` frames
  received while waiting for `CMD_COMMIT_DISTRIBUTED` are silently consumed and discarded.
- `close()` shuts down the heartbeat scheduler and closes the socket.

## Stats Integration

`MasterCoordinator` records per-node counters via `StatsRegistry`:

```
nodeStats(originNodeId).deltasPushed().incrementAndGet()   // on success
nodeStats(originNodeId).txCommitted().incrementAndGet()    // on success
nodeStats(originNodeId).conflictsRejected().incrementAndGet() // on conflict
```

Pass a `NoOpStatsRegistry` (default in `DistributedMdbServer`) to incur zero overhead.
