# MDB Native — C++ Architecture

## Component Overview

```mermaid
graph TD
    MAIN["main_server.cpp\nCLI parsing · server wiring"]
    SHMEM_SRV["ShmemServer\nshared memory command loop\nworker thread pool"]
    SOCK_SRV["SocketServer\nTCP accept loop\nUDP recv loop"]
    CACHE["CachingFragmentStore\nwrite-behind queue\nread LRU cache\npack file writer"]
    FILE_FS["FileFragmentStore\nC++ filesystem IO\nper-file shared_mutex"]
    COMP["Compressor\nLZ4 compress/decompress\nZSTD compress/decompress\nidentity fallback"]
    TX["TxManager\noptimistic version locking\ncommitTx / rollbackTx"]
    DISK[(Fragment files\n.frag + .pack)]

    MAIN --> SHMEM_SRV
    MAIN --> SOCK_SRV
    SHMEM_SRV --> CACHE
    SOCK_SRV --> CACHE
    CACHE --> FILE_FS
    SHMEM_SRV --> COMP
    SOCK_SRV --> COMP
    SHMEM_SRV --> TX
    SOCK_SRV --> TX
    FILE_FS --> DISK
    CACHE --"pack / frag files"--> DISK
```

## Class Diagram

```mermaid
classDiagram
    class FragmentStore {
        <<abstract>>
        +save(FragmentPath, data, size) int
        +load(FragmentPath) vector
        +remove(FragmentPath) int
        +exists(FragmentPath) bool
    }

    class FileFragmentStore {
        -basePath_ string
        +save(FragmentPath, data, size) int
        +load(FragmentPath) vector
        +remove(FragmentPath) int
        +exists(FragmentPath) bool
        +resolveFilePath(FragmentPath) string
    }

    class CacheConfig {
        +writeCacheEnabled bool
        +flushQueueMaxFragments int
        +flushQueueTimeoutMs int
        +packingEnabled bool
        +packMinFragments int
        +packMaxSizeBytes int64
        +readCacheEnabled bool
        +readCacheMaxEntries int
        +readCacheMaxBytes int64
        +readCacheTtlMs int
        +disabled() CacheConfig
        +defaults() CacheConfig
    }

    class CachingFragmentStore {
        -delegate_ shared_ptr
        -cfg_ CacheConfig
        -writeQueue_ deque
        -flushThread_ thread
        -rcMap_ unordered_map
        +save(FragmentPath, data, size) int
        +load(FragmentPath) vector
        +remove(FragmentPath) int
        +exists(FragmentPath) bool
        +flush()
        +flushSnapshot(snapshot)
        +close()
    }

    class ShmemServer {
        -cfg_ Config
        -store_ shared_ptr
        -cachingStore_ ptr
        -txManager_ TxManager
        +initialize() int
        +run()
        +stop()
    }

    class SocketServer {
        -cfg_ Config
        -store_ shared_ptr
        -cachingStore_ ptr
        -txManager_ TxManager
        +start() int
        +stop()
    }

    FragmentStore <|-- FileFragmentStore
    FragmentStore <|-- CachingFragmentStore
    CachingFragmentStore --> FileFragmentStore : delegates to
    CachingFragmentStore --> CacheConfig : configured by
    ShmemServer --> FragmentStore : uses
    SocketServer --> FragmentStore : uses
```

## Write-Behind Queue Flow

```mermaid
sequenceDiagram
    participant Client
    participant Cache as CachingFragmentStore
    participant BG as Background thread
    participant Delegate as FileFragmentStore
    participant Disk

    Client->>Cache: save(fp, data)
    Cache->>Cache: enqueue WriteEntry
    Note over Cache: if queue full, notify BG thread
    BG->>Cache: timer fires or queue full
    Cache->>BG: drain queue
    BG->>Delegate: save individual .frag OR write .pack
    Delegate->>Disk: write file
```

## Commit-TX Flush Sequence

```mermaid
sequenceDiagram
    participant Java as Java client
    participant SHM as Shared memory
    participant Srv as ShmemServer
    participant Cache as CachingFragmentStore
    participant TX as TxManager

    Java->>SHM: COMMIT_TX slot (PENDING)
    Srv->>SHM: CAS PENDING to IN_PROGRESS
    Srv->>Cache: flushSnapshot(txSnapshot)
    Cache->>Cache: extract matching entries from queue
    Cache-->>Srv: flushed to disk
    Srv->>TX: commitTx(basePath, txSnap, targetSnap)
    TX-->>Srv: 0 (ok)
    Srv->>SHM: DONE
    SHM-->>Java: poll DONE
```
