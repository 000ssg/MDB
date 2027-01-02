# mdb-server-java — Pure Java MDB Server

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.3.0-SNAPSHOT](https://img.shields.io/badge/version-0.3.0-SNAPSHOT-orange)
![Tests 150](https://img.shields.io/badge/tests-150-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

Drop-in replacement for the C++ `mdb-server` process. Same shared-memory + TCP + UDP protocols;
no CMake or C++ toolchain required.

> See [doc/ARCHITECTURE.md](doc/ARCHITECTURE.md) for component rationale and design decisions.

## Quick Start

```bash
# Build
cd /path/to/MDB
mvn install -DskipTests

# Run
java -jar mdb-server-java/target/mdb-server-java-0.1.0-SNAPSHOT.jar \
    --shmem /tmp/mdb_shmem \
    --base /data/mdb
```

## Command-Line Arguments

| Argument | Default | Description |
|----------|---------|-------------|
| `--shmem <path>` | (required) | Path to the shared memory backing file |
| `--base <path>` | (required) | Root directory for fragment files |
| `--slots <n>` | 16 | Number of command slots |
| `--arena <bytes>` | 268435456 | Data arena size (256 MB) |
| `--rows-per-fragment <n>` | 65535 | Max rows per fragment |
| `--compression [cpp_side\|java_side]` | `cpp_side` | Compression ownership |
| `--tx-mode [none\|client\|server]` | `none` | Transaction management mode |
| `--tcp-port <n>` | -1 (disabled) | TCP listen port (0 = ephemeral) |
| `--udp-port <n>` | -1 (disabled) | UDP listen port (0 = ephemeral) |
| `--workers <n>` | available processors | Number of shmem worker threads |
| `--cache-flush-size <n>` | 64 | Write queue size trigger |
| `--cache-flush-timeout-ms <n>` | 500 | Write queue timeout trigger |
| `--cache-packing` | true | Enable pack file grouping |
| `--no-cache-packing` | — | Disable pack file grouping |
| `--cache-read-max-entries <n>` | 10000 | Read cache max entry count |
| `--cache-read-max-mb <n>` | 128 | Read cache max size (MB) |
| `--cache-read-ttl-ms <n>` | 60000 | Read cache TTL (ms) |
| `--no-cache` | — | Disable all caching |

## Port Announcements

When TCP/UDP ports are enabled, the server prints to stdout:
```
[mdb-java-server] TCP listening on port 9999
[mdb-java-server] UDP listening on port 9998
```

This format is compatible with `ShmemServerProcess` (which parses `[mdb-server]` prefix).

## Cache Configuration

See `doc/CACHING.md` for detailed tuning guidance.

## Feature Parity with C++ Server

Both servers expose exactly the same commands over the same wire protocol:

| Feature | Java server | C++ server |
|---------|------------|-----------|
| SAVE / LOAD / DELETE / EXISTS | Yes | Yes |
| COMMIT\_TX / ROLLBACK\_TX | Yes | Yes |
| SHUTDOWN command | Yes | Yes |
| CPP\_SIDE and JAVA\_SIDE compression | Yes | Yes |
| Write-behind cache | Yes (`--cache-flush-size`) | Yes (`--cache-write`) |
| Read LRU cache | Yes (`--cache-read-max-entries`) | Yes (`--cache-read`) |
| Pack file support | Yes | Yes |
| flushSnapshot before commit | Yes | Yes |
| TCP and UDP sockets | Yes | Yes |

See `doc/JAVA_VS_CPP_SERVER.md` for detailed comparison.

## In-Process Testing

Use `JavaMdbServerThread` to start the server in a background thread without subprocess overhead:

```java
JavaMdbServer server = JavaMdbServer.builder()
    .shmemPath("/tmp/test_shmem")
    .basePath("/tmp/test_data")
    .commandSlots(4)
    .arenaSize(16L * 1024 * 1024)
    .cacheConfig(CacheConfig.disabled())
    .build();

try (JavaMdbServerThread thread = new JavaMdbServerThread(server)) {
    thread.start();
    // Wait for shmem file to appear, then connect with ShmemFragmentStore
}
```
