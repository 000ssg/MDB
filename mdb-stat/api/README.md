# mdb-stat-api — Interfaces and Enums

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 0](https://img.shields.io/badge/tests-0-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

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
