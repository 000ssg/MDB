# Java Server vs C++ Server vs JNI — Comparison

Module: `mdb-server-java` | Class: `JavaMdbServer`

---

## 1. Architecture Overview

| Aspect | C++ Server (`mdb-server`) | Java Server (`JavaMdbServer`) | JNI (`JniFragmentStore`) |
|--------|--------------------------|-------------------------------|--------------------------|
| Process model | Separate C++ process | In-JVM or separate JVM process | In-JVM native call |
| IPC mechanism | Shared memory file (`mmap`) | Shared memory file (`MappedByteBuffer`) | Direct JNI (no IPC) |
| File I/O | C++ `std::filesystem` + `fwrite` | Java `FileChannel`, `Files` | C++ via JNI |
| Compression | C++ LZ4/Snappy/ZSTD | Java LZ4/Snappy/ZSTD | C++ via JNI |
| Transaction management | Optional server-side | Not yet implemented | Not applicable |
| Monitoring | None | JFR events (cache + storage) | JFR events (save/load) |
| Build dependency | CMake + C++20 compiler | Maven only | CMake + JNI header |
| Protocol | Shmem slots + TCP + UDP | Same shmem slot layout + TCP + UDP | None (direct call) |
| Cache layer | No | `mdb-cache` (configurable) | Via `CachingFragmentStore` |

---

## 2. When to Use Each

### C++ Server

Best for:
- **Minimum JVM overhead** — native process has no GC pauses
- **Maximum native throughput** — direct system calls without JNI or ByteBuffer boundaries
- **Multi-language clients** — any language that can mmap and read the slot layout
- **Existing deployments** — already integrated into C++ infrastructure

Limitations:
- Requires CMake and C++20 compiler on the build host
- No JFR integration (cannot observe C++ behavior from Java tooling)
- Cannot use `mdb-cache` directly (cache must be applied on the Java client side)

### Java Server

Best for:
- **Single JVM deployment** — no native build step; run with `java -jar mdb-server-java-*.jar`
- **Full JFR integration** — server-side cache events, GC, thread scheduling all in one recording
- **Easier debugging** — attach any JVM debugger, profiler, or heap analyzer
- **Cache colocation** — the server itself benefits from the cache (not just the client)
- **Containerized environments** — one Docker image, no native library paths

Limitations:
- JVM startup overhead (~0.5–1 s)
- GC pauses can introduce latency spikes (mitigated by G1/ZGC)
- ByteBuffer-based memory access is slower than direct pointer arithmetic for very small slots

### JNI (`JniFragmentStore`)

Best for:
- **Lowest single-operation latency** — no shmem round-trip, direct function call
- **Single-process workloads** — the JVM is the entire application
- **C++ code reuse** — existing C++ fragment store logic with no behavioral changes

Limitations:
- Single process only (no multi-client, no multi-language)
- CMake + native library required
- Any JNI bug can crash the JVM

---

## 3. Benchmark Results

Run with: `mvn test -pl mdb-server-java -Dmdb.integration=true -Dmdb.server.path=.../mdb-server`

The benchmark in `JavaVsCppBenchmarkTest` tests 100 saves + 350 loads with 65,535-row fragments.

| Scenario | Description | Expected Range |
|----------|-------------|----------------|
| `BASELINE_JAVA_NO_CACHE` | Java server, cache disabled | Baseline Java I/O |
| `JAVA_WITH_CACHE` | Java server, default cache | Faster repeated reads |
| `JAVA_WITH_PACKING` | Java server, pack files enabled | Faster for bulk writes |
| `BASELINE_CPP_NO_CACHE` | C++ server, no client cache | Native I/O baseline |
| `CPP_WITH_CLIENT_CACHE` | C++ server + client-side `CachingFragmentStore` | Best of both |

Actual numbers vary by hardware and OS. Run `JavaVsCppBenchmarkTest` with `-Dmdb.integration=true`
to collect measurements. JFR files are written to `$TMPDIR/mdb_<scenario>.jfr`.

### Observation Guidelines

When analysing JFR recordings:
- Compare `jdk.FileRead` event counts: Java server with cache should show far fewer file reads than no-cache variants
- `ssg.mdb.cache.CacheHit` events should dominate `CacheMiss` events on repeated-load patterns
- GC events (`jdk.GarbageCollection`) reveal if cache pressure is triggering collections
- `jdk.FileWrite` events for the pack scenario should show fewer, larger writes vs individual-write scenarios

---

## 4. JFR Analysis Observations

The Java server emits:
- `ssg.mdb.cache.CacheHit` / `CacheMiss` — per read operation
- `ssg.mdb.cache.Flush` — per write queue flush (includes pack file path and fragment count)

To compare scenarios in JMC (Java Mission Control):
1. Open `$TMPDIR/mdb_JAVA_WITH_CACHE.jfr` and `$TMPDIR/mdb_BASELINE_JAVA_NO_CACHE.jfr` side by side
2. Compare total `jdk.FileRead` durations — cache should reduce this significantly
3. Check `ssg.mdb.cache.Flush` events for trigger=TIMEOUT vs SIZE distribution

---

## 5. Cache Impact by Variant

| Variant | Cache location | Effect |
|---------|---------------|--------|
| C++ server + Java client | Client-side `CachingFragmentStore` | Client reads cached; saves still go through shmem |
| Java server | Server-side `CachingFragmentStore` | Server reads/writes cached; multiple clients share benefit |
| JNI + cache | Client-side `CachingFragmentStore` | In-process cache; most efficient for single-process |

The Java server's cache is more effective for multi-client scenarios because the cache is shared across all shmem workers — if client A saves a fragment, client B's load hits the server's read cache.

---

## 6. Quick Start

### Start Java Server

```bash
java --add-opens java.base/java.nio=ALL-UNNAMED \
     -jar mdb-server-java-1.0.0-SNAPSHOT.jar \
     --shmem /tmp/mdb_shmem \
     --base /data/mdb \
     --slots 16 \
     --tcp-port 9999 \
     --cache-read-max-mb 256
```

### Connect from Java Client (shmem)

```java
MdbConfig config = MdbConfig.defaults("/data/mdb")
    .withIntegrationMode(IntegrationMode.SHARED_MEMORY_IPC);
ShmemChannel channel = new ShmemChannel("/tmp/mdb_shmem", config.arenaSize() + ...);
ShmemFragmentStore store = new ShmemFragmentStore(channel, config);
```

### In-Process Test Server

```java
try (JavaMdbServerThread thread = new JavaMdbServerThread(
    JavaMdbServer.builder()
        .shmemPath("/tmp/test_shmem")
        .basePath("/tmp/test_data")
        .cacheConfig(CacheConfig.defaults())
        .build())) {
    thread.start();
    // use ShmemFragmentStore or TcpFragmentStore as client
}
```

---

## 7. Recommendation

For most use cases: **Java server + `CacheConfig.defaults()`**.

Rationale:
- No native build step
- Full JFR visibility
- Cache colocated with server (shared across all clients)
- Adequate throughput for typical column-store workloads

Use the **C++ server** when:
- Sub-millisecond P99 latency is required
- You already have C++ infrastructure
- Non-Java clients need to access the store

Use **JNI** when:
- Everything runs in a single JVM process
- Lowest per-operation latency is the primary goal
- Native build infrastructure is available and maintained
