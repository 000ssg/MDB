# mdb-distributed — Requirements

## Functional Requirements

| ID  | Requirement                                                                                        | Status    |
|-----|----------------------------------------------------------------------------------------------------|-----------|
| R1  | Nodes operate in exactly one role: MASTER, REMOTE, or STANDALONE                                  | ✅ Done   |
| R2  | Master serialises all incoming delta merges; conflict detection is hash-based, first-wins          | ✅ Done   |
| R3  | After a successful merge, master broadcasts CMD_SYNC_NOTIFY to all other connected remotes         | ✅ Done   |
| R4  | Remote nodes connect to the master's coordination port (data port + 1) at startup                 | ✅ Done   |
| R5  | Handshake (CMD_NODE_READY / CMD_SYNC_SNAPSHOT) establishes the current authoritative snapshot     | ✅ Done   |
| R6  | Heartbeat (CMD_HEARTBEAT) is sent every 30 s to keep the connection alive                         | ✅ Done   |
| R7  | Master broadcasts CMD_VACUUM_NOTIFY with full fragment-ID remapping after a vacuum operation       | ✅ Done   |
| R8  | Two-phase commit (CMD_PREPARE_TX / CMD_COMMIT_PREPARED / CMD_ABORT_PREPARED) is available as an   | ✅ Done   |
|     | alternative commit protocol via `CommitProtocol.TWO_PHASE_COMMIT`                                 |           |
| R9  | STANDALONE mode (null or empty ClusterConfig) incurs zero distributed overhead                    | ✅ Done   |
| R10 | Remote-side reads against the local fragment cache succeed even when the master is unreachable     | ✅ Done   |
| R11 | Binary delta format: fragment-count header followed by per-fragment meta JSON + raw data           | ✅ Done   |
| R12 | Distributed wire frame: 4-byte BE command id, 4-byte BE payload length, UTF-8 JSON payload        | ✅ Done   |
| R13 | Stats counters (deltasPushed, txCommitted, conflictsRejected) reported per remote node ID         | ✅ Done   |
| R14 | MasterChannel reconnects with exponential back-off on connection loss (up to 30 s deadline)       | ✅ Done   |
| R15 | Master failure is fatal for write operations on remotes; no automatic failover                    | ✅ Done   |

## Non-Functional Requirements

| ID  | Requirement                                                                                 | Status    |
|-----|---------------------------------------------------------------------------------------------|-----------|
| NF1 | Coordination port traffic is strictly separated from client data port traffic               | ✅ Done   |
| NF2 | `MasterCoordinator.handlePushDelta` is thread-safe (synchronized per instance)              | ✅ Done   |
| NF3 | `MasterChannel.pushDelta` is thread-safe (synchronized per channel)                         | ✅ Done   |
| NF4 | No dependency on the 512-byte shmem-slot format in the distributed protocol                 | ✅ Done   |
| NF5 | Distributed module does not modify `mdb-core` or `mdb-api`                                 | ✅ Done   |

## Design Decisions

### Protocol: Length-Prefixed JSON over TCP

A custom 4+4+JSON framing was chosen over HTTP, gRPC, or binary-only protocols because:

- It is trivially readable with `DataInputStream`/`DataOutputStream` — no external library dependency.
- JSON payloads are self-describing, which simplifies debugging and future extensibility.
- The binary delta body is appended raw after the header frame, keeping the framing simple while
  still allowing efficient transfer of large fragment data.
- The 512-byte shmem-slot format used on the data port is unsuitable for inter-node coordination
  because slot semantics (PENDING/IN_PROGRESS/DONE state machine) do not apply to multi-step
  distributed exchanges.

### Conflict Policy: Optimistic First-Wins

Optimistic concurrency (no distributed locks, first merge wins) was chosen over pessimistic locking
because:

- Most workloads write to disjoint fragment sets; conflicts are rare.
- Holding a distributed lock across a network round trip would block all remotes during any write.
- The existing `FileFragmentStore.commitDelta` already provides hash-based conflict detection,
  allowing the distributed layer to reuse it without modification.
- Losing remotes receive a clear conflict result and can retry with a fresh snapshot.

### Failover: Fatal Master Failure

No automatic master promotion is implemented because:

- Split-brain (two nodes both believing they are master) would corrupt the fragment store.
- Correct leader election requires a consensus algorithm (Raft, Paxos), which is out of scope.
- Operators are expected to restart the master process; remotes buffer reads from their local
  cache in the meantime.

### Port Assignment: Data Port + 1 for Coordination

A fixed offset of +1 from the data port was chosen because:

- It requires no additional configuration parameter.
- It is deterministic: any node that knows the master's data port can derive the coordination port.
- It keeps client traffic and inter-node traffic on clearly separate sockets, simplifying firewall
  rules and connection handling code.

### Default Commit Protocol: OPTIMISTIC_DELTA

`OPTIMISTIC_DELTA` is the default because it requires only one round trip (push + commit response)
versus two for `TWO_PHASE_COMMIT` (prepare + commit). `TWO_PHASE_COMMIT` is available for
workloads that require all-or-nothing atomicity across nodes at the cost of higher latency.

---

## Commit: unify_0_2_0 Phase 3 — coverage policy (2026-12-31)

### Changes
(nested sub-modules — this aggregator owns their `doc/` tier)

- mdb-distributed/core: LINE floor 20 % (baseline 22.51 % — server-side tests are tag-gated).
- mdb-distributed/server: tag-gated-only (`@Tag("integration")`) — no floor in the normal run; measured in the gated run.
- mdb-distributed/api: contract-only (no in-module tests) — the gate skips it.
- Floors live in root `build.gradle.kts` `coverageFloors`; ledger: root `doc/plans/coverage/WIP_COVERAGE.md`.

---

## Commit: unify_0_2_0 Phase 4 — testing (2026-12-31)

### Changes
(nested sub-modules — this aggregator owns their `doc/` tier)

- Dual-reactor run consistency: the pure-Java cluster suite in `server/`
  (`@Tag("integration")`) was run by default in Maven but excluded in Gradle.
  Maven surefire now excludes it by default (root `surefire.excludedGroups`
  property, `-Pintegration` opt-in) and Gradle gains the mirror opt-in
  `-PincludeIntegration=true` — both reactors run the same test set in the
  normal run. Both gated opt-ins verified: 32 run / 2 skip (the
  `CppMasterInteropTest` methods, additionally property-gated).
- Run policy documented in `README.md` (Test Run Policy section).
