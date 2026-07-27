# Temporary Namespace (`_temp`)

## Overview

The `_temp` namespace is a reserved, session-scoped storage area for transient tables that exist only for the duration of a transaction. It is never persisted to the live snapshot and never propagated across nodes in a distributed cluster.

## Semantics

| Property | Behaviour |
|----------|-----------|
| Commit to `_live` | **Never.** `TransactionManagerImpl` skips `_temp` fragments at step 4 (merge). |
| Rollback cleanup | Normal — the whole tx snapshot directory is deleted, taking `_temp` fragments with it. |
| Delta push to master (Java) | **Never.** `RemoteFragmentStore.commitDelta` filters `_temp/` before calling `masterChannel.pushDelta`, and `DeltaPushProtocol.readDelta` on the master side also skips `_temp` namespace frames. |
| Delta push to master (C++) | **Never.** `DistributedServer.applyDelta` skips any fragment whose `ns` field equals `_temp`. `TxManager.listTxFragments` also skips `_temp/` paths. |
| Foreign keys referencing `_temp` | Not permitted from other namespaces into `_temp`. |
| `_temp` referencing other namespaces | Allowed. |

## API

```java
import ssg.mdb.api.TemporaryNamespace;

TemporaryNamespace.NAME;          // "_temp"
TemporaryNamespace.isTemporary(ns); // true if ns.equals("_temp")
```

Defined in `mdb-api/src/main/java/ssg/mdb/api/TemporaryNamespace.java`.

## Implementation Details

### Java `TransactionManagerImpl` (`mdb-tx`)

In `commit()`, step 4 (merge loop), fragments with `TemporaryNamespace.isTemporary(txId.namespace())` are skipped. The fragment still exists in the tx snapshot and is cleaned up in step 5.

### Java `RemoteFragmentStore` (`mdb-distributed/core`)

`commitDelta()` calls `filterTempNamespace(txDir)` which copies the tx directory to a sibling `_filtered` dir, excluding anything under `txDir/_temp/`. If no `_temp` subdir is found, the original txDir is used unchanged (no copy overhead).

### Java `DeltaPushProtocol` (`mdb-distributed/core`)

`readDelta()` skips deserialising fragments whose `ns` field equals `_temp`. This provides a second line of defence on the master side.

### C++ `TxManager` (`native`)

`listTxFragments()` skips any relative path starting with `_temp/`. The constant `TxManager::TEMP_NAMESPACE = "_temp"` is available for reuse.

### C++ `DistributedServer` (`native`)

`applyDelta()` reads the fragment count and each fragment's metadata, then skips writing any fragment to the tx snapshot directory if its `ns` field equals `_temp`.
