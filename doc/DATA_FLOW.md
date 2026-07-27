# MDB Data Flow — All Four Modes

MDB supports 2 integration modes × 2 compression modes = **4 operational combinations**.
This document provides a detailed data flow for each.

## Optional Cache Layer

Both the C++ `mdb-server` and the Java `mdb-server-java` support an optional caching layer that
wraps the underlying `FileFragmentStore`. When enabled:

- **SAVE** enqueues into a write-behind queue; a background thread flushes to disk after a timeout or
  when the queue is full. If enough fragments accumulate, they are written as a single `.pack` file.
- **LOAD** first checks the read LRU cache (configurable max entries, max bytes, TTL), then the write
  queue, then the underlying store.
- **COMMIT\_TX** calls `flushSnapshot(txSnapshot)` before merging to guarantee all pending writes for
  that transaction are on disk before the commit proceeds.

The cache layer is transparent to clients; it does not affect the wire protocol.

## Combination Matrix

| Combination | Integration | Compression | Java sends | C++ receives | File on disk |
|------------|-------------|-------------|-----------|--------------|-------------|
| A | JNI | SERVER_SIDE | Raw bytes | Raw bytes | Compressed |
| B | JNI | CLIENT_SIDE | Compressed bytes | Compressed bytes | Compressed |
| C | IPC | SERVER_SIDE | Raw bytes via shmem | Raw bytes | Compressed |
| D | IPC | CLIENT_SIDE | Compressed bytes via shmem | Compressed bytes | Compressed |

---

## Combination A: JNI + SERVER_SIDE compression

### SAVE

```mermaid
sequenceDiagram
    participant App
    participant JFS  as JniFragmentStore
    participant JNI  as MdbNative
    participant JB   as jni_bridge.cpp
    participant Comp as Compressor (C++)
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>JFS: save(Fragment uncompressed)
    JFS->>JNI: save(basePath, id, data[], compressionMode=0)
    JNI->>JB:  native save call
    JB->>Comp: compress(raw, size, LZ4)
    Comp-->>JB: compressed bytes
    JB->>FS:   save(path, compressed)
    FS->>Disk: write .frag file
```

### LOAD

```mermaid
sequenceDiagram
    participant App
    participant JFS  as JniFragmentStore
    participant JNI  as MdbNative
    participant JB   as jni_bridge.cpp
    participant Comp as Compressor (C++)
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>JFS: load(FragmentId)
    JFS->>JNI: load(basePath, id, compressionMode=0)
    JNI->>JB:  native load call
    JB->>FS:   load(path)
    FS->>Disk: read .frag file
    Disk-->>FS: compressed bytes
    FS-->>JB:  compressed bytes
    JB->>Comp: decompress(compressed, LZ4)
    Comp-->>JB: raw bytes
    JB-->>JFS: byte[] raw
    JFS-->>App: Fragment uncompressed
```

**Key property**: Java never sees compressed bytes. JNI byte array always contains raw data.

---

## Combination B: JNI + CLIENT_SIDE compression

### SAVE

```mermaid
sequenceDiagram
    participant App
    participant CDM  as ColumnDataManager
    participant CC   as CompressionCodec
    participant JFS  as JniFragmentStore
    participant JNI  as MdbNative
    participant JB   as jni_bridge.cpp
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>CDM: writeColumn(...)
    CDM->>CC:  compress(raw)
    CC-->>CDM: compressed bytes
    CDM->>JFS: save(Fragment compressed, mode=CLIENT_SIDE)
    JFS->>JNI: save(basePath, id, compressed[], compressionMode=1)
    JNI->>JB:  native save call
    Note over JB: compressionMode=1 — no C++ compression
    JB->>FS:   save(path, compressed as-is)
    FS->>Disk: write .frag file
```

### LOAD

```mermaid
sequenceDiagram
    participant App
    participant CDM  as ColumnDataManager
    participant CC   as CompressionCodec
    participant JFS  as JniFragmentStore
    participant JB   as jni_bridge.cpp
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>CDM: readColumn(...)
    CDM->>JFS: load(FragmentId)
    JFS->>JB:  native load call, compressionMode=1
    JB->>FS:   load(path)
    FS->>Disk: read .frag file
    Disk-->>FS: compressed bytes
    Note over JB: compressionMode=1 — return as-is
    JB-->>JFS: byte[] compressed
    JFS-->>CDM: Fragment compressed
    CDM->>CC:  decompress(compressed)
    CC-->>CDM: raw bytes
    CDM-->>App: raw column data
```

**Key property**: C++ is a pure byte-store. Java controls all compression decisions.

---

## Combination C: IPC + SERVER_SIDE compression

### SAVE

```mermaid
sequenceDiagram
    participant App
    participant SFS  as ShmemFragmentStore
    participant SHM  as Shared Memory
    participant SRV  as mdb-server
    participant Comp as Compressor (C++)
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>SFS:  save(Fragment uncompressed)
    SFS->>SHM:  copy raw bytes to slot arena region
    SFS->>SHM:  write slot cmd=SAVE status=PENDING
    SRV->>SHM:  CAS PENDING -> IN_PROGRESS
    SRV->>SHM:  read raw bytes from arena
    SRV->>Comp: compress(raw, LZ4)
    Comp-->>SRV: compressed bytes
    SRV->>FS:   save(path, compressed)
    FS->>Disk:  write .frag file
    SRV->>SHM:  set status=DONE
    SFS->>SHM:  poll status=DONE, release slot
    SFS-->>App: done
```

### LOAD

```mermaid
sequenceDiagram
    participant App
    participant SFS  as ShmemFragmentStore
    participant SHM  as Shared Memory
    participant SRV  as mdb-server
    participant Comp as Compressor (C++)
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>SFS:  load(FragmentId)
    SFS->>SHM:  write slot cmd=LOAD status=PENDING
    SRV->>SHM:  CAS PENDING -> IN_PROGRESS
    SRV->>FS:   load(path)
    FS->>Disk:  read .frag file
    Disk-->>FS: compressed bytes
    FS-->>SRV:  compressed bytes
    SRV->>Comp: decompress(compressed, LZ4)
    Comp-->>SRV: raw bytes
    SRV->>SHM:  copy raw to slot arena, set dataOff/dataSize
    SRV->>SHM:  set status=DONE
    SFS->>SHM:  read raw bytes from arena
    SFS-->>App: Fragment uncompressed
```

**Key property**: Shared memory arena always holds raw (uncompressed) data.

---

## Combination D: IPC + CLIENT_SIDE compression

### SAVE

```mermaid
sequenceDiagram
    participant App
    participant CC   as CompressionCodec
    participant SFS  as ShmemFragmentStore
    participant SHM  as Shared Memory
    participant SRV  as mdb-server
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>SFS:  save(Fragment uncompressed)
    SFS->>CC:   compress(raw)
    CC-->>SFS:  compressed bytes
    SFS->>SHM:  copy compressed bytes to slot arena
    SFS->>SHM:  write slot cmd=SAVE compressionMode=CLIENT_SIDE status=PENDING
    SRV->>SHM:  CAS PENDING -> IN_PROGRESS
    Note over SRV: CLIENT_SIDE — no decompression
    SRV->>FS:   save(path, compressed as-is)
    FS->>Disk:  write .frag file
    SRV->>SHM:  set status=DONE
    SFS->>SHM:  poll DONE, release slot
```

### LOAD

```mermaid
sequenceDiagram
    participant App
    participant CC   as CompressionCodec
    participant SFS  as ShmemFragmentStore
    participant SHM  as Shared Memory
    participant SRV  as mdb-server
    participant FS   as FragmentStore (C++)
    participant Disk

    App->>SFS:  load(FragmentId)
    SFS->>SHM:  write slot cmd=LOAD compressionMode=CLIENT_SIDE status=PENDING
    SRV->>SHM:  CAS PENDING -> IN_PROGRESS
    SRV->>FS:   load(path)
    FS->>Disk:  read .frag file
    Disk-->>FS: compressed bytes (opaque to C++)
    FS-->>SRV:  compressed bytes
    SRV->>SHM:  copy compressed to slot arena, set dataOff/dataSize
    SRV->>SHM:  set status=DONE
    SFS->>SHM:  read compressed bytes from arena
    SFS->>CC:   decompress(compressed)
    CC-->>SFS:  raw bytes
    SFS-->>App: Fragment uncompressed
```

**Key property**: Shared memory arena holds **compressed** data. C++ is a pure byte-store.

---

## Comparison of Approaches

| Concern | JNI | Shared Memory IPC |
|---------|-----|-------------------|
| Latency | Very low (no IPC overhead) | Low (polling, ~200 µs granularity) |
| Concurrency | One native call per JVM thread | 128-slot ring buffer, N worker threads |
| Fault isolation | C++ crash kills JVM | C++ crash is isolated; Java detects via timeout |
| Deployment | Single binary (JVM embeds native lib) | Two binaries; server must be running |
| Debugging | One process in debugger | Two processes; shared memory inspectable independently |
| Memory model | JVM heap + native heap | Shared memory segment visible to both sides |

| Concern | SERVER_SIDE compression | CLIENT_SIDE compression |
|---------|---------------------|----------------------|
| Compression library location | C++ (lz4, zstd) | Java (lz4-java, zstd-jni) |
| Shared memory content | Raw bytes | Compressed bytes |
| Flexibility | C++ controls algorithm per fragment | Java can use any JVM codec |
| Arena bandwidth | Larger writes (raw > compressed) | Smaller writes (compressed) |
| Complexity | C++ must know the algorithm | Java must track originalSize for decompress |
