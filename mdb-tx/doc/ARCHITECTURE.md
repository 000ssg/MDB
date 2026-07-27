# mdb-tx Architecture

## Component Diagram

```mermaid
graph TD
    App["Application"]
    TFS["TransactionalFragmentStore"]
    TM["TransactionManager"]
    TMI["TransactionManagerImpl"]
    TXI["TransactionImpl"]
    CD["ConflictDetector"]
    DCD["DefaultConflictDetector"]
    FS["FragmentStore"]
    FR["FragmentRegistry"]

    App --> TFS
    App --> TM
    TM --> TMI
    TMI --> TXI
    TMI --> CD
    CD --> DCD
    TMI --> FS
    TMI --> FR
    TFS --> FS
```

## Transaction Lifecycle

```mermaid
stateDiagram-v2
    [*] --> Active : begin / beginNested
    Active --> Committed : commit
    Active --> RolledBack : rollback
    Committed --> [*]
    RolledBack --> [*]
```

## Conflict Detection Flow

```mermaid
sequenceDiagram
    participant App
    participant TMI as TransactionManagerImpl
    participant Store as FragmentStore
    participant CD as ConflictDetector

    App->>TMI: commit(tx, target)
    TMI->>TMI: version check per fragment
    alt version conflict
        TMI->>App: ConflictException
    end
    TMI->>Store: load(txFragment)
    TMI->>Store: load(baseFragment)
    TMI->>CD: isConflict(id, txData, baseData)
    alt content conflict
        TMI->>App: ConflictException
    end
    TMI->>Store: save to targetSnapshot
    TMI->>Store: delete tx snapshot fragments
    TMI->>App: success
```

## Nested Transactions

```mermaid
graph TD
    Live["Live snapshot (empty string)"]
    OuterSnap["_tx_outerID snapshot"]
    InnerSnap["_tx_innerID snapshot"]

    InnerSnap -->|"commit inner -> outer"| OuterSnap
    OuterSnap -->|"commit outer -> live"| Live
```

Inner tx reads fall back to outer tx snapshot, which in turn falls back to live.
