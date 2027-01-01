# mdb-server-java — Server Variant Compliance

Feature compliance across the seven server variants (four Java, three C++).
Proven by `ServerComplianceTest` in this module; the C++ variants run only
with `mdb.integration=true` and a built `native/build/mdb-server`.

## Server Variants Under Test

| ID | Variant | Transport | Test Class |
|----|---------|-----------|------------|
| JAVA_INMEM | Java in-memory | Direct call | ServerComplianceTest |
| JAVA_TCP | Java TCP | TCP socket | ServerComplianceTest |
| JAVA_UDP | Java UDP | UDP datagram | ServerComplianceTest.UdpFeatures |
| JAVA_SHMEM | Java Shmem | Shared memory | ServerComplianceTest |
| CPP_TCP | C++ TCP | TCP socket | @EnabledIfSystemProperty(named="mdb.integration") |
| CPP_UDP | C++ UDP | UDP datagram | @EnabledIfSystemProperty(named="mdb.integration") |
| CPP_SHMEM | C++ Shmem | Shared memory | @EnabledIfSystemProperty(named="mdb.integration") |

To run with C++ variants enabled:

```bash
mvn test -pl mdb-server-java -Dtest=ServerComplianceTest \
    -Dmdb.integration=true \
    -Dmdb.server.path=$(pwd)/native/build/mdb-server
```

## Feature Compliance Matrix

| Feature | JAVA_INMEM | JAVA_TCP | JAVA_UDP | JAVA_SHMEM | CPP_TCP | CPP_UDP | CPP_SHMEM |
|---------|------------|----------|----------|------------|---------|---------|-----------|
| LOAD/SAVE | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| DELETE/EXISTS | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| CMD_COMMIT_TX | ✓ (file) | ✓ | ✗ | ✓ | ✓* | ✗ | ✓* |
| CMD_ROLLBACK_TX | ✓ (file) | ✓ | ✗ | ✓ | ✓* | ✗ | ✓* |
| _temp skip on commit | ✓ | ✓ | N/A | ✓ | ✓* | N/A | ✓* |
| Partial fragment (.pfrag) receive | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| .pfrag auto-encode on send | N/A | N/A | ✓ (Java client) | N/A | N/A | ✗ | N/A |
| Fragment search (CMD_SEARCH_FRAGMENTS) | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| Capabilities (CMD_CAPABILITIES) | N/A | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| CAP_STRUCTURED (0x01) | N/A | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| CAP_DATA_TYPES (0x02) | N/A | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| Structured fragments (save+load) | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| Distributed cmds (coord port only) | N/A | N/A | N/A | N/A | N/A | N/A | N/A |
| Dist cmd on data port → err 99 | N/A | ✓ | N/A | N/A | ✓* | N/A | ✓* |
| Vacuum | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| Cascade delete | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |
| Delta snapshots | ✓ | ✓ | ✓ | ✓ | ✓* | ✓* | ✓* |

\* requires `mdb.integration=true` and the C++ binary built via
`cd native && cmake .. && make -j4`.

## Test Class Location

`mdb-server-java/src/test/java/ssg/mdb/server/ServerComplianceTest.java`.

The test lives in `mdb-server-java` (not `mdb-ipc`) because `mdb-server-java` depends on
`mdb-ipc`, not the other way around. Placing it here lets the test use
`JavaMdbServer`, `JavaMdbServerThread`, `InMemoryFragmentStore`, `TcpFragmentStore`,
`UdpFragmentStore`, and `ShmemFragmentStore` all from the same classpath.

## Notable Behavioural Differences

### java-udp auto-encodes partial fragments, cpp-udp does not

`java-udp` (`UdpFragmentStore`) automatically encodes sparse structured fragments as
`.pfrag` partial fragments before transmission when fewer than 25% of rows are modified
(`PartialFragmentDecider.PARTIAL_THRESHOLD = 0.25`). This keeps transmissions within
the macOS 9 KB UDP datagram limit for large columns.

`cpp-udp` does not implement this optimization — the C++ client always sends the full
fragment. For large columns with sparse updates, callers must either pre-fragment or use
`cpp-tcp` instead.

### UDP has no transaction support

Neither `java-udp` nor `cpp-udp` exposes `CMD_COMMIT_TX` or `CMD_ROLLBACK_TX`. Transactions
require `TcpFragmentStore` (via `TcpServerTransactionManager`) or `ShmemFragmentStore`
(via `ShmemServerTransactionManager`).

### Distributed commands return error 99 on data ports

Any command in the range 20-29 (`CMD_PUSH_DELTA` … `CMD_SYNC_NOTIFY`) sent to a regular
data port (TCP, UDP, or shmem) returns error code 99. These commands are handled exclusively
by the dedicated coordination port (`DistributedServer --coord-port` in C++,
`RemoteNodeAcceptor coordPort` in Java).
