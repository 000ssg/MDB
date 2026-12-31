# Distributed Protocol Reference

This document describes the MDB inter-node protocol used when running a cluster of MDB
nodes in master-remote topology.

See also: `AGENTS.md` → **Server Variants** table, [doc/FRAGMENT_FORMAT.md](FRAGMENT_FORMAT.md) → Partial Fragments.

---

## Table of Contents

1. [Cluster Topology](#cluster-topology)
2. [Starting a Cluster](#starting-a-cluster)
3. [Coordination Port](#coordination-port)
4. [Wire Protocol](#wire-protocol)
5. [Command Reference (20-29)](#command-reference)
6. [Two-Phase Commit (2PC)](#two-phase-commit)
7. [Delta Push Protocol](#delta-push-protocol)
8. [SYNC_NOTIFY Broadcast](#sync-notify-broadcast)
9. [C++ Master vs Java Master](#cpp-vs-java-master)
10. [Temporary Namespace Filtering](#temporary-namespace)

---

<a id="cluster-topology"></a>
## Cluster Topology

MDB uses a **single-master star** topology: one master node owns the authoritative fragment
store; one or more remote nodes cache data locally and push committed deltas to the master.

```
          ┌─────────────────────────────┐
          │  MASTER node                │
          │  data port  :P              │
          │  coord port :P+1            │
          └──────────┬──────────────────┘
                     │ coordination TCP
          ┌──────────┴──────────────────┐
          │                             │
   REMOTE node-1                  REMOTE node-2
   data port :R1                  data port :R2
   coord → master:P+1             coord → master:P+1
```

- **Master** stores the authoritative `_live/` snapshot.
- **Remotes** maintain a local replica and push commit deltas to the master.
- Coordination traffic is strictly **remote → master** for delta pushes and **master → remotes** for notifications.

---

<a id="starting-a-cluster"></a>
## Starting a Cluster

### Java master

```java
DistributedConfig cfg = DistributedConfig.of(masterDesc, allNodes);
DistributedMdbServer master = new DistributedMdbServer(basePath, port, cfg);
master.start();
```

The master listens on `coordPort = port + 1` (via `RemoteNodeAcceptor`).

### Java remote

```java
DistributedConfig cfg = DistributedConfig.of(remoteDesc, allNodes);
DistributedMdbServer remote = new DistributedMdbServer(basePath, port, cfg);
remote.start(); // connects to master via MasterChannel
```

On commit, `RemoteFragmentStore.commitDelta` pushes the delta to the master's `coordPort`.

### C++ master

The C++ `mdb-server` binary can act as a master for Java remote nodes using the `--coord-port` flag:

```bash
./mdb-server --base /data/mdb --tcp-port 9000 --coord-port 9001 --no-shmem
# or with shmem:
./mdb-server --shmem /tmp/mdb_shmem --base /data/mdb --tcp-port 9000 --coord-port 9001
```

The `DistributedServer` binds on `coordPort` and accepts TCP connections from Java remote nodes.

---

<a id="coordination-port"></a>
## Coordination Port

The coordination port is always `tcpPort + 1`. It is kept separate from the data port to
prevent distributed frames from being misinterpreted by shmem/TCP data clients.

| Port       | Protocol          | Traffic                               |
|------------|-------------------|---------------------------------------|
| `P`        | shmem/TCP/UDP     | Client data connections               |
| `P+1`      | distributed frame | Remote → master delta push; master → remote notifications |

---

<a id="wire-protocol"></a>
## Wire Protocol

Every message on the coordination port uses the **distributed frame format**:

```
[4 bytes BE: command id]
[4 bytes BE: payload length in bytes]
[payload: UTF-8 JSON string]
```

There is no session-level handshake beyond the `CMD_NODE_READY` → `CMD_SYNC_SNAPSHOT` exchange.
Each frame is independent and fully self-describing.

### Delta Binary Extension

After a `CMD_PUSH_DELTA` header frame, binary delta data follows immediately:

```
[4 bytes BE: fragment count]
  for each fragment:
    [4 bytes BE: meta JSON length]
    [meta JSON bytes — UTF-8: {"snapshot":…, "ns":…, "table":…, "col":…, "id":…, "sfrag":…}]
    [4 bytes BE: data length]
    [data bytes — raw .sfrag or .pfrag bytes]
```

---

<a id="command-reference"></a>
## Command Reference (20-29)

| ID | Constant                | Direction          | Description                                       |
|----|-------------------------|--------------------|---------------------------------------------------|
| 20 | `CMD_PUSH_DELTA`        | remote → master    | Delta snapshot for merging; binary delta follows  |
| 21 | `CMD_COMMIT_DISTRIBUTED`| master → remote    | Merge result: success, conflict, or error         |
| 22 | `CMD_PREPARE_TX`        | master → remotes   | 2PC prepare phase broadcast                       |
| 23 | `CMD_COMMIT_PREPARED`   | master → remotes   | 2PC commit phase broadcast                        |
| 24 | `CMD_ABORT_PREPARED`    | master → remotes   | 2PC abort phase broadcast                         |
| 25 | `CMD_VACUUM_NOTIFY`     | master → remotes   | Post-vacuum fragment ID remapping (no-op in current C++ impl) |
| 26 | `CMD_NODE_READY`        | remote → master    | Handshake: remote announces itself                |
| 27 | `CMD_SYNC_SNAPSHOT`     | master → remote    | Handshake reply: current authoritative snapshot   |
| 28 | `CMD_HEARTBEAT`         | bidirectional      | Keep-alive ping (30-second interval in Java impl) |
| 29 | `CMD_SYNC_NOTIFY`       | master → remotes   | Unsolicited notification: a peer commit succeeded |

Commands 20-29 are **not handled** by `SocketServer`, `ShmemServer`, or `JavaMdbServer` /
`JavaTcpServer` — those servers return **error code 99** for any command in this range.

---

<a id="two-phase-commit"></a>
## Two-Phase Commit (2PC)

2PC ensures that either all nodes commit or all abort, at the cost of two network round-trips.

### Flow

```
MASTER                        REMOTE-1               REMOTE-2
  │                               │                      │
  │──CMD_PREPARE_TX(22) ─────────▶│                      │
  │──CMD_PREPARE_TX(22) ──────────┼─────────────────────▶│
  │                               │                      │
  │◀─ ACK ────────────────────────│                      │
  │◀─ ACK ─────────────────────────────────────────────── │
  │                               │                      │
  │ (all ACKs received — commit)  │                      │
  │                               │                      │
  │──CMD_COMMIT_PREPARED(23) ────▶│                      │
  │──CMD_COMMIT_PREPARED(23) ─────┼─────────────────────▶│
  │                               │                      │
```

If any remote NAKs or times out during PREPARE, the master sends `CMD_ABORT_PREPARED(24)` to
all participants instead of `CMD_COMMIT_PREPARED`.

### Java Implementation

`RemoteNodeAcceptor` handles 2PC fully:
- `CMD_PREPARE_TX(22)` — broadcasts PREPARE to all registered `RemoteNodeProxy` streams.
- `CMD_COMMIT_PREPARED(23)` — broadcasts COMMIT to all proxies.
- `CMD_ABORT_PREPARED(24)` — broadcasts ABORT to all proxies.

`MasterChannel` adds `prepareTx()`, `commitPrepared()`, and `abortPrepared()` client methods.

### C++ Implementation

`DistributedServer` implements the same three handlers by iterating `clientFds_` and writing
the frame to each connected remote descriptor. This is 2PC v1 — no timeout or per-remote ACK
tracking yet.

---

<a id="delta-push-protocol"></a>
## Delta Push Protocol

### Full vs Partial Selection

`DeltaPushProtocol.writeDelta()` selects the fragment encoding before transmission:

```
modifiedRows / totalRows < 0.25  →  .pfrag  (PartialFragmentDecider.PARTIAL_THRESHOLD)
otherwise                        →  .sfrag  (full fragment)
```

Partial encoding is transparent to the receiver: the presence of `PFRAG_MAGIC` in the data
bytes triggers `mergePartialIntoFull()` on the receiving side.

### Temporary Namespace Filtering

Before serialising a delta, `DeltaPushProtocol` (and `RemoteFragmentStore.commitDelta()`)
filter out all fragments whose namespace is `_temp`. These fragments are local session state
and must never be replicated to the master.

See [Temporary Namespace](#temporary-namespace) below for full semantics.

### Partial Fragment Binary Layout

See [doc/FRAGMENT_FORMAT.md](FRAGMENT_FORMAT.md) → **Partial fragments (.pfrag)** for the complete field-by-field
binary layout and merge algorithm.

---

<a id="sync-notify-broadcast"></a>
## SYNC_NOTIFY Broadcast

After the master successfully commits a remote's delta (via `CMD_PUSH_DELTA`), it sends
`CMD_SYNC_NOTIFY(29)` to **all other** connected remotes so they can update their local
replicas.

### Java master (`RemoteNodeAcceptor`)

Iterates all registered `RemoteNodeProxy` instances and writes a `CMD_SYNC_NOTIFY` frame to
each one's output stream, excluding the originating remote.

### C++ master (`DistributedServer`)

Iterates `clientFds_` and writes the frame to each descriptor. Because the C++ implementation
uses raw file descriptors without async I/O, a slow remote can block the broadcast. The Java
implementation uses per-proxy buffered streams and is therefore preferred for production use.

---

<a id="cpp-vs-java-master"></a>
## C++ Master vs Java Master

| Feature                        | C++ `DistributedServer`          | Java `RemoteNodeAcceptor`          |
|--------------------------------|----------------------------------|------------------------------------|
| Transport                      | TCP, activated via `--coord-port`| TCP on `coordPort = dataPort + 1`  |
| Delta push                     | Full 2PC v1 (no ACK tracking)    | Full 2PC with per-proxy streams    |
| `CMD_SYNC_NOTIFY` broadcast    | `clientFds_` fd iteration        | Per-proxy buffered stream write    |
| `CMD_VACUUM_NOTIFY` (25)       | No-op stub                       | Dispatched to MasterCoordinator    |
| 2PC timeout                    | Not implemented                  | Configurable per-phase timeout     |
| Partial fragment support       | `mergePartialIntoFull()` in `TxManager` | `FileFragmentStore.mergePartialIntoFull()` |
| Stats integration              | None                             | `StatsRegistry` per-node counters  |
| Recommended for                | Embedded / low-latency scenarios | Production clusters                |

### C++ master limitations (v1)

- No `CMD_SYNC_NOTIFY` forwarding to other remotes (no-op on receipt).
- No vacuum broadcast from C++ master.
- No read-your-writes guarantee across nodes (reads are always local).

---

<a id="temporary-namespace"></a>
## Temporary Namespace Filtering

MDB reserves the `_temp` namespace for session-scoped fragments. These are **never replicated**
to the master.

| Layer | Mechanism |
|-------|-----------|
| Java `RemoteFragmentStore.commitDelta()` | Skips any fragment path whose namespace equals `_temp` |
| C++ `TxManager.commitTx()` | Skips `_temp` fragments during snapshot merge |
| `DeltaPushProtocol.writeDelta()` | Filters `_temp` from the delta fragment list before serialization |

This means `_temp` data remains on the local node only and is automatically discarded when the
session or transaction ends. See [doc/TEMPORARY_NAMESPACE.md](TEMPORARY_NAMESPACE.md) for full
semantics of the temporary namespace.
