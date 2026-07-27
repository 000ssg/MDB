# mdb-shmem Architecture

## Purpose
Protocol definition module. Provides the byte-level encoding/decoding of the shared memory
segment, shared between `mdb-jni` (where it's used for data passing via byte arrays) and
`mdb-ipc` (where it drives command dispatch).

## Layout Invariant
Every constant in `ShmemLayout.java` must match the corresponding constant in
`native/include/shmem_layout.h`. A mismatch causes silent data corruption.

## CommandSlot Accessor Pattern
`CommandSlot` wraps a `ByteBuffer.duplicate()` so concurrent slot access from multiple threads
uses independent position/limit state. Each slot in the array is an independent communication
channel between one Java thread and the C++ server.
