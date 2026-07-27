# mdb-core Architecture

## Purpose
Manages the in-memory logical schema and coordinates fragment I/O without implementing any
storage or compression logic.

## Component Diagram

```mermaid
graph TD
    DB[DatabaseImpl]
    NS[NamespaceRegistry]
    SS[SnapshotRegistry]
    FR[FragmentRegistry]
    CDM[ColumnDataManager]
    SCAN[DbScanner]
    STORE[FragmentStore interface]

    DB --> NS
    DB --> SS
    DB --> FR
    DB --> CDM
    DB --> SCAN
    CDM --> STORE
    CDM --> FR
    SCAN --> NS
    SCAN --> SS
    SCAN --> FR
```

## Snapshot Model
`createSnapshot(name)` copies all `FragmentRegistry` entries from snapshot="" to snapshot=name.
It does **not** copy data files. The C++ server reads whichever file path is requested;
if snapshots need independent data files, the caller must also copy the underlying files.

## Thread Safety
Registries use `ConcurrentHashMap` / `CopyOnWriteArrayList`. Multi-step operations like
`createSnapshot` are not atomic across the three registries; callers needing strict isolation
should serialize at the application level.
