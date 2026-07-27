# mdb-stat-api — Interfaces and Enums

## Types

| Type             | Kind      | Description                                                |
|------------------|-----------|------------------------------------------------------------|
| `StatsLevel`     | enum      | `MINIMAL`, `TRANSACTION`, `NODE`                           |
| `OpType`         | enum      | `LOAD`, `SAVE`, `DELETE`, `SEARCH`, `VACUUM`, `DROP`       |
| `StatsRegistry`  | interface | Root registry; factory point for all sub-registries        |
| `ServerStats`    | interface | Server-wide counters; always present                       |
| `TxStats`        | interface | Per-transaction counters; `TRANSACTION`+ only              |
| `NodeStats`      | interface | Per-node distributed counters; `NODE` only                 |
| `StatsSnapshot`  | record    | Immutable `Map<String,Long>` of all counter values         |

## Counter Name Conventions

| Prefix                           | Example                                     |
|----------------------------------|---------------------------------------------|
| `server.<name>`                  | `server.bytesRead`, `server.txCommitted`    |
| `tx.<txId>.<name>`               | `tx.tx-001.rowsInserted`                    |
| `tx.<txId>.table.<qt>.<name>`    | `tx.tx-001.table.live/ns/orders.rowsInserted` |
| `node.<nodeId>.<name>`           | `node.node-a.deltasPushed`                  |

## ServerStats counters

`opsTotal`, `bytesRead`, `bytesWritten`, `fragmentsRead`, `fragmentsWritten`,
`txCommitted`, `txRolledBack`, `vacuumCount`, `dropCount`.

## TxStats counters

`rowsInserted`, `rowsUpdated`, `rowsDeleted`, `fragmentsRead`, `fragmentsWritten`,
`bytesRead`, `bytesWritten`, plus per-table `tableRowsInserted(qualifiedTable)` and
`tableRowsDeleted(qualifiedTable)`.

## NodeStats counters

`deltasPushed`, `conflictsRejected`, `syncsSent`, `bytesReceived`, `bytesSent`,
`txCommitted`, `txRolledBack`.
