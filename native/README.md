# MDB Native — C++ Fragment Store and IPC Server

This directory contains all C++ source code for the MDB project. It produces two artifacts:

| Artifact | Description |
|----------|-------------|
| `libmdb_jni.dylib` / `libmdb_jni.so` | JNI shared library loaded in-process by the Java `mdb-jni` module |
| `mdb-server` | Standalone IPC server process used by the Java `mdb-ipc` and `mdb-server-java` modules |

## Build

```bash
# Install dependencies (macOS)
brew install lz4 zstd

cd native
mkdir -p build && cd build
cmake .. -DCMAKE_BUILD_TYPE=Release
make -j$(nproc)
```

Outputs land in `native/build/`.

## Run Tests

```bash
cd native/build
ctest --output-on-failure
```

## Running the Server

```bash
./mdb-server \
    --shmem /tmp/mdb_shmem \
    --base /data/mdb \
    --slots 16 \
    --arena 268435456 \
    --compression cpp_side \
    --tx-mode none \
    --tcp-port 9999 \
    --udp-port 9998
```

## Complete CLI Flag Reference

### Core flags

| Flag | Default | Description |
|------|---------|-------------|
| `--shmem PATH` | `/tmp/mdb_shmem` | Path to shared memory backing file |
| `--base PATH` | `/tmp/mdb` | Root directory for fragment files |
| `--slots N` | 16 | Number of command slots |
| `--arena BYTES` | 268435456 | Data arena size (256 MB) |
| `--rows-per-fragment N` | 65535 | Max rows per fragment |
| `--compression MODE` | `cpp_side` | Compression owner: `cpp_side` or `java_side` |
| `--tx-mode MODE` | `none` | Transaction mode: `none`, `client`, or `server` |
| `--tcp-port N` | -1 (disabled) | TCP listen port (0 = OS-assigned) |
| `--udp-port N` | -1 (disabled) | UDP listen port (0 = OS-assigned) |
| `--no-shmem` | — | Disable shared memory; run TCP/UDP only |

### Cache flags

| Flag | Default | Description |
|------|---------|-------------|
| `--cache-write` | off | Enable write-behind queue |
| `--cache-read` | off | Enable read LRU cache |
| `--cache-queue-max N` | 256 | Max fragments before forced flush |
| `--cache-queue-ms N` | 500 | Write queue flush timeout (ms) |
| `--cache-packing` | off | Enable pack file grouping on flush |
| `--cache-pack-min N` | 8 | Min fragments per pack file |
| `--cache-pack-max N` | 16777216 | Max pack file size (bytes) |
| `--cache-read-entries N` | 1024 | Max read cache entries |
| `--cache-read-bytes N` | 67108864 | Max read cache bytes (64 MB) |
| `--cache-read-ttl N` | 30000 | Read cache TTL (ms) |

## Source Layout

```
native/
  include/             Public headers
    mdb_types.h        Enums: CompressionMode, CommandType, FragmentPath, etc.
    fragment_store.h   FragmentStore (abstract) + FileFragmentStore (concrete)
    fragment_cache.h   CacheConfig struct + CachingFragmentStore class
    compressor.h       Compressor: compress/decompress LZ4/ZSTD
    tx_manager.h       TxManager: commitTx/rollbackTx
    shmem_layout.h     Shared memory byte offsets (mirrors ShmemLayout.java)
    shmem_server.h     ShmemServer class
    socket_server.h    SocketServer class (TCP + UDP)
  src/                 Implementation files
    fragment_store.cpp FileFragmentStore file I/O
    fragment_cache.cpp CachingFragmentStore write queue, read LRU, pack files
    compressor.cpp     LZ4 / ZSTD / identity compressor
    tx_manager.cpp     Optimistic-concurrency transaction logic
    shmem_server.cpp   Shared memory command loop
    socket_server.cpp  TCP accept loop + UDP recv loop
    main_server.cpp    main() — CLI parsing and server wiring
    jni_bridge.cpp     JNI entry points for Java mdb-jni module
  test/                GoogleTest unit tests
    fragment_store_test.cpp
    compressor_test.cpp
    structured_fragment_test.cpp
  CMakeLists.txt       CMake build definition
  doc/
    ARCHITECTURE.md    C++ component diagram
```

## Structured Fragments

Fragments whose payload begins with magic `0x4642445F42444D53` ("SMDB\_FBD" LE) are
**structured fragments**. They are stored with the `.sfrag` extension; plain fragments use `.frag`.
Servers try `.sfrag` first on load and detect the magic on save.

### `.sfrag` Header Layout

| Offset | Size | Field |
|--------|------|-------|
| 0 | 8 | `STRUCT_MAGIC` (LE int64) |
| 8 | 4 | `header_size` (LE int32, bytes of header that follow — NOT including these 12 bytes) |
| 12 | 4+n | min_size (4) + min_value (n bytes) |
| … | 4+m | max_size (4) + max_value (m bytes) |
| … | 40 | count\_all, count\_inserted, count\_modified, count\_deleted, count\_upserted (5 × LE int64) |
| … | 4 | state (0=NEW, 1=PARTIAL, 2=DELETED) |
| … | 8 | last\_change\_ms (LE int64) |
| … | 4+k | row\_flags\_size (4) + row\_flags (k bytes; 4 bits per row, 2 per byte) |
| 12+header_size | … | fragment data |

Only the data portion is compressed; the header is always stored uncompressed to allow
min/max scanning without decompression.

## Commands

| Code | Name | Description |
|------|------|-------------|
| 1 | `LOAD` | Load fragment by path |
| 2 | `SAVE` | Save fragment (structured-aware; compresses data only for `.sfrag`) |
| 3 | `DELETE` | Delete fragment (removes both `.sfrag` and `.frag`) |
| 4 | `EXISTS` | Check fragment existence |
| 5 | `SHUTDOWN` | Gracefully stop server |
| 6 | `COMMIT_TX` | Commit transaction snapshot |
| 7 | `SEARCH_FRAGMENTS` | Server-side range search of `.sfrag` files by min/max |
| 8 | `CAPABILITIES` | Return capability bitmask (bit 0 = `CAP_STRUCTURED = 0x01`) |

Shmem servers write `1` at `HEADER_STRUCTURED_SUPPORT` (offset 44) during initialization so
clients can detect structured support without sending `CMD_CAPABILITIES`.
