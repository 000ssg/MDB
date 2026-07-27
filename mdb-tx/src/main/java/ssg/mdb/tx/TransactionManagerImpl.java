package ssg.mdb.tx;

import ssg.mdb.api.*;
import ssg.mdb.api.TemporaryNamespace;
import ssg.mdb.api.StructuredFragmentValidator;
import ssg.mdb.core.FragmentRegistry;
import ssg.mdb.core.TypeValidator;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.ArrayList;

/**
 * Optimistic-concurrency transaction manager.
 *
 * <h3>Conflict detection</h3>
 * Each commit increments a global {@code version} counter. Every committed fragment
 * records the version at which it was last committed. A transaction started at
 * version V conflicts if any of its written fragments was committed by another
 * transaction at version > V (i.e., someone else committed that fragment after
 * this tx started).
 *
 * <h3>Content check hook</h3>
 * After the version check, {@link ConflictDetector#isConflict} is called for each
 * fragment. The default implementation always returns false (no content conflict).
 * Replace via the constructor to add domain-specific merge logic.
 *
 * <h3>Nested transactions</h3>
 * The inner tx's base snapshot is the parent tx's {@code txSnapshot}. Commit merges
 * inner into parent's snapshot (not into live). Conflict check compares against
 * fragments written in the parent tx.
 */
public final class TransactionManagerImpl implements TransactionManager {

    private final FragmentStore store;
    private final FragmentRegistry registry;
    private final ConflictDetector conflictDetector;
    private TableDescriptorStore tableDescriptorStore;
    private final TypeValidator typeValidator = new TypeValidator();

    /** fragmentPath -> last commit version */
    private final ConcurrentHashMap<String, Long> fragmentVersions = new ConcurrentHashMap<>();
    private final AtomicLong globalVersion = new AtomicLong(0);

    public TransactionManagerImpl(FragmentStore store, FragmentRegistry registry) {
        this(store, registry, DefaultConflictDetector.INSTANCE);
    }

    public TransactionManagerImpl(FragmentStore store, FragmentRegistry registry,
                                   ConflictDetector conflictDetector) {
        this.store = store;
        this.registry = registry;
        this.conflictDetector = conflictDetector;
    }

    /** Set a table descriptor store for type validation during commit. */
    public void setTableDescriptorStore(TableDescriptorStore tds) {
        this.tableDescriptorStore = tds;
    }

    @Override
    public Transaction begin(String baseSnapshot) {
        long ver = globalVersion.get();
        String id = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return new TransactionImpl(id, baseSnapshot, null, ver);
    }

    @Override
    public Transaction beginNested(Transaction parent) {
        long ver = globalVersion.get();
        String id = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return new TransactionImpl(id, parent.txSnapshot(), parent, ver);
    }

    @Override
    public void commit(Transaction tx, String targetSnapshot) throws MdbException {
        // Flush tx snapshot from write-behind cache so fragment files exist on disk
        if (store instanceof SnapshotFlushable sf) {
            sf.flushSnapshot(tx.txSnapshot());
        }
        Set<FragmentId> written = tx.writtenFragments();
        if (written.isEmpty()) { return; } // nothing to commit

        // -- 1. Nested tx: conflict = parent tx also modified the same fragment -----------
        if (tx.parent() != null) {
            for (FragmentId txId : written) {
                FragmentId parentEquivalent = reSnapshot(txId, tx.parent().txSnapshot());
                if (tx.parent().writtenFragments().contains(parentEquivalent)) {
                    rollback(tx);
                    throw new ConflictException(txId.toPath(), "nested tx conflicts with parent tx write");
                }
            }
        }

        // -- 2. Version-based conflict check (top-level txs only) ----------------------
        if (tx.parent() == null) {
            for (FragmentId txId : written) {
                String path = toTargetPath(txId, targetSnapshot);
                Long lastVer = fragmentVersions.get(path);
                if (lastVer != null && lastVer > tx.startVersion()) {
                    rollback(tx);
                    throw new ConflictException(path,
                        "committed at version " + lastVer + " after tx start " + tx.startVersion());
                }
            }
        }

        // -- 2b. Structured fragment validation (commit invariants) -------------------
        for (FragmentId txId : written) {
            Fragment txFragment = store.load(txId);
            if (txFragment != null && txFragment.isStructured()) {
                StructuredFragmentValidator.validateForCommit(txFragment.meta());
            }
        }

        // -- 2c. Type validation (if TableDescriptorStore is wired) ------------------
        if (tableDescriptorStore != null) {
            List<ValidationReport.ValidationError> allErrors = new ArrayList<>();
            for (FragmentId txId : written) {
                Fragment txFragment = store.load(txId);
                if (txFragment == null || !txFragment.isStructured()) continue;

                TableDescriptor td = tableDescriptorStore.load(
                    tx.txSnapshot(), txId.namespace(), txId.table());
                if (td == null) continue; // untyped table

                ColumnDescriptor colDesc = td.column(txId.column());
                if (colDesc == null) continue; // untyped column

                FragmentId baseId = reSnapshot(txId, tx.baseSnapshot());
                Fragment baseFragment = store.load(baseId);

                List<TypeValidator.ValidationError> errors =
                    typeValidator.validateFragment(txFragment, colDesc, baseFragment, false);
                for (TypeValidator.ValidationError e : errors) {
                    allErrors.add(e.toReportError());
                }

                // Reference integrity
                if (colDesc.type() == ColumnType.REFERENCE) {
                    List<TypeValidator.ValidationError> refErrors =
                        typeValidator.validateReferences(txFragment, colDesc, store, targetSnapshot);
                    for (TypeValidator.ValidationError e : refErrors) {
                        allErrors.add(e.toReportError());
                    }
                }
            }
            if (!allErrors.isEmpty()) {
                rollback(tx);
                throw new TypeValidationException(ValidationReport.fail(allErrors));
            }
        }

        // -- 3. Content-based conflict check (extension point, dummy by default) --------
        for (FragmentId txId : written) {
            Fragment txFragment = store.load(txId);
            if (txFragment == null) continue; // was deleted in tx — no content to check

            FragmentId baseId = reSnapshot(txId, tx.baseSnapshot());
            Fragment baseFragment = store.load(baseId);
            byte[] originalData = baseFragment != null ? baseFragment.data() : null;

            if (conflictDetector.isConflict(txId, txFragment.data(), originalData)) {
                rollback(tx);
                FragmentId targetId = reSnapshot(txId, targetSnapshot);
                throw new ConflictException(targetId.toPath(), "content conflict detected");
            }
        }

        // -- 4. Merge: copy each tx fragment to targetSnapshot -------------------------
        long commitVersion = globalVersion.incrementAndGet();
        for (FragmentId txId : written) {
            if (TemporaryNamespace.isTemporary(txId.namespace())) {
                continue; // never commit _temp fragments to live/target
            }
            Fragment txFragment = store.load(txId);
            FragmentId targetId = reSnapshot(txId, targetSnapshot);

            if (txFragment == null) {
                // DELETE in tx: remove from target
                store.delete(targetId);
                registry.unregister(targetId);
            } else {
                // WRITE in tx: save to target
                store.save(Fragment.uncompressed(targetId, txFragment.data()));
                registry.register(targetId);
                fragmentVersions.put(targetId.toPath(), commitVersion);
            }
        }

        // -- 5. Cleanup tx snapshot ----------------------------------------------------
        deleteTxFragments(tx);
    }

    @Override
    public void rollback(Transaction tx) throws MdbException {
        // Flush tx snapshot from write-behind cache so we can delete from disk
        if (store instanceof SnapshotFlushable sf) {
            sf.flushSnapshot(tx.txSnapshot());
        }
        deleteTxFragments(tx);
    }

    // -- helpers -----------------------------------------------------------------------

    private void deleteTxFragments(Transaction tx) throws MdbException {
        for (FragmentId txId : tx.writtenFragments()) {
            store.delete(txId);
            registry.unregister(txId);
        }
    }

    private static String toTargetPath(FragmentId txId, String targetSnapshot) {
        return reSnapshot(txId, targetSnapshot).toPath();
    }

    private static FragmentId reSnapshot(FragmentId id, String snapshot) {
        return new FragmentId(snapshot, id.namespace(), id.table(), id.column(), id.fragmentId());
    }
}
