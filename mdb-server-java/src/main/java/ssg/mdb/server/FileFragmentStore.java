package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentDecoded;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentMeta;
import ssg.mdb.core.ColumnValueCodec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.stream.Stream;

/**
 * Pure Java implementation of fragment file I/O.
 *
 * <ul>
 *   <li>Save: creates parent directories, writes atomically (write-then-rename).
 *       If the payload begins with {@link StructuredPayload#STRUCT_MAGIC} it is saved as
 *       {@code <id>.sfrag}; otherwise as {@code <id>.frag}.
 *   <li>Load: tries {@code .sfrag} first, then {@code .frag}.
 *   <li>Delete: removes both {@code .sfrag} and {@code .frag} if present.
 *   <li>Exists: checks either extension.
 *   <li>searchFragments: scans {@code .sfrag} files and applies the min/max comparison.
 * </ul>
 *
 * Per-path {@link ReentrantReadWriteLock} prevents concurrent read/write on the same fragment.
 */
public class FileFragmentStore implements FragmentStore {

    private final Path basePath;
    private static final ConcurrentHashMap<String, ReentrantReadWriteLock> LOCKS = new ConcurrentHashMap<>();

    public FileFragmentStore(Path basePath) {
        this.basePath = basePath;
    }

    @Override
    public void save(Fragment fragment) throws MdbException {
        // If the fragment data is a partial fragment (.pfrag), merge it into the existing
        // full .sfrag rather than storing the partial bytes directly.
        if (PartialFragmentPayload.isPartial(fragment.data())) {
            savePartial(fragment);
            return;
        }

        byte[] data;
        boolean structured;
        if (fragment.isStructured()) {
            // Optionally apply rank-prefix encoding for indexed columns
            byte[] fragData = maybeAddRankPrefixes(fragment);
            data = StructuredPayload.encode(fragment.meta(), fragData);
            structured = true;
        } else {
            data = fragment.data();
            structured = StructuredPayload.isStructured(data); // handle pre-encoded payloads
        }

        FragmentId id = fragment.id();

        // Delta-snapshot support: if the current snapshot is a delta, save into delta dir.
        // Also remove from deletions if it was previously deleted in this delta.
        String snapshotDir = id.snapshot() == null || id.snapshot().isBlank() ? "_live" : id.snapshot();
        Path snapRoot = basePath.resolve(snapshotDir);
        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            Path metaFile = snapRoot.resolve("_delta_meta.json");
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(metaFile);
                String relPath = relativeFragPath(id, structured);
                if (delta.isDeleted(relPath)) {
                    delta = delta.withoutDeletion(relPath);
                    delta.save(metaFile);
                }
            } catch (IOException ignored) {}
        }

        Path target = resolveWithExt(id, structured);
        ReentrantReadWriteLock lock = lockFor(target.toString());
        lock.writeLock().lock();
        try {
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, data);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new MdbStorageException("FileFragmentStore save failed: " + id.toPath(), e);
        } finally {
            lock.writeLock().unlock();
        }

        // Update PK index for unique/compositeUnique columns
        if (fragment.isStructured()) {
            updatePkIndex(fragment);
        }
    }

    /**
     * Apply rank-prefix encoding to indexed columns if schema is available.
     * Returns the (possibly transformed) fragment data bytes.
     */
    private byte[] maybeAddRankPrefixes(Fragment fragment) {
        if (!fragment.isStructured()) return fragment.data();
        FragmentId id = fragment.id();
        try {
            FileTableDescriptorStore tds = tableDescriptorStore();
            TableDescriptor td = tds.load(id.snapshot(), id.namespace(), id.table());
            if (td == null) return fragment.data();
            ColumnDescriptor desc = td.column(id.column());
            if (desc == null || !desc.indexed()) return fragment.data();

            boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY || desc.type() == ColumnType.DECIMAL;
            if (variable) {
                return ColumnValueCodec.addRankPrefixesVariable(fragment.data(), desc);
            } else {
                return ColumnValueCodec.addRankPrefixesFixed(fragment.data(), desc);
            }
        } catch (Exception ignored) {
            return fragment.data();
        }
    }

    /**
     * Relative path of a fragment file from the snapshot root.
     * Used as key in the delta deletions set.
     */
    private String relativeFragPath(FragmentId id, boolean sfrag) {
        String fname = id.fragmentId() + (sfrag ? ".sfrag" : ".frag");
        return id.namespace() + "/" + id.table() + "/" + id.column() + "/" + fname;
    }

    /**
     * Update the PK index for a unique or compositeUnique column, if schema is available.
     */
    private void updatePkIndex(Fragment fragment) {
        if (!fragment.isStructured()) return;
        FragmentId id = fragment.id();
        try {
            FileTableDescriptorStore tds = tableDescriptorStore();
            TableDescriptor td = tds.load(id.snapshot(), id.namespace(), id.table());
            if (td == null) return;
            ColumnDescriptor desc = td.column(id.column());
            if (desc == null || (!desc.unique() && !desc.compositeUnique())) return;

            String snapshotDir = id.snapshot() == null || id.snapshot().isBlank() ? "_live" : id.snapshot();
            Path pkFile = basePath.resolve(snapshotDir)
                                   .resolve(id.namespace())
                                   .resolve(id.table())
                                   .resolve("_pkindex.json");

            PrimaryKeyIndex pkIndex;
            try {
                pkIndex = Files.exists(pkFile)
                    ? PrimaryKeyIndex.load(pkFile)
                    : PrimaryKeyIndex.empty(id.table(), List.of(id.column()));
            } catch (IOException e) {
                pkIndex = PrimaryKeyIndex.empty(id.table(), List.of(id.column()));
            }

            // Remove old entries for this fragment, then add new ones
            pkIndex.removeEntry(id.fragmentId());

            byte[] fragData = fragment.data();
            boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY || desc.type() == ColumnType.DECIMAL;
            // Add entries from the fragment (fixed-size only for now)
            if (!variable) {
                int valueSize = ColumnValueCodec.fixedValueSize(desc.type());
                int entrySize = 1 + valueSize;
                int n = fragData.length / entrySize;
                for (int row = 0; row < n; row++) {
                    int off = row * entrySize;
                    byte flag = fragData[off];
                    if (flag == 0 || flag == 1) continue;
                    byte[] enc = Arrays.copyOfRange(fragData, off + 1, off + 1 + valueSize);
                    pkIndex.addEntry(List.of(toHex(enc)), id.fragmentId(), row);
                }
            }

            pkIndex.save(pkFile);
        } catch (Exception ignored) {
            // PK index update is best-effort; don't fail the save
        }
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        return loadFromSnapshot(id, id.snapshot(), new HashSet<>());
    }

    private Fragment loadFromSnapshot(FragmentId id, String snapshot, Set<String> visited)
            throws MdbException {
        if (snapshot == null) snapshot = "";
        if (!visited.add(snapshot)) return null; // cycle guard

        String snapshotDir = snapshot.isBlank() ? "_live" : snapshot;
        Path snapRoot = basePath.resolve(snapshotDir);

        // Delta-chain lookup
        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(
                    snapRoot.resolve("_delta_meta.json"));

                // Try in this delta first
                Fragment f = loadDirect(id, snapshotDir);
                if (f != null) return f;

                // Check if explicitly deleted in this delta
                for (boolean sfrag : new boolean[]{true, false}) {
                    String relPath = relativeFragPath(id, sfrag);
                    if (delta.isDeleted(relPath)) return null; // deleted
                }

                // Recurse to base
                FragmentId baseId = new FragmentId(delta.baseSnapshot(),
                    id.namespace(), id.table(), id.column(), id.fragmentId());
                return loadFromSnapshot(baseId, delta.baseSnapshot(), visited);
            } catch (IOException e) {
                // Fall through to direct load
            }
        }

        return loadDirect(id, snapshotDir);
    }

    private Fragment loadDirect(FragmentId id, String snapshotDir) throws MdbException {
        for (boolean sfrag : new boolean[]{true, false}) {
            Path target = basePath.resolve(snapshotDir)
                .resolve(id.namespace()).resolve(id.table())
                .resolve(id.column())
                .resolve(id.fragmentId() + (sfrag ? ".sfrag" : ".frag"));
            ReentrantReadWriteLock lock = lockFor(target.toString());
            lock.readLock().lock();
            try {
                if (!Files.exists(target)) continue;
                byte[] data = Files.readAllBytes(target);
                if (sfrag && StructuredPayload.isStructured(data)) {
                    Object[] parts = StructuredPayload.decode(data);
                    StructuredFragmentMeta meta = (StructuredFragmentMeta) parts[0];
                    byte[] fragData = (byte[]) parts[1];
                    return Fragment.structured(id, fragData, meta);
                }
                return Fragment.uncompressed(id, data);
            } catch (IOException e) {
                throw new MdbStorageException("FileFragmentStore load failed: " + id.toPath(), e);
            } finally {
                lock.readLock().unlock();
            }
        }
        return null;
    }

    /**
     * Load raw bytes (not decoded) — used internally by servers so that the wire format
     * is preserved intact (metadata header + compressed data).
     * Delta-chain aware.
     */
    public byte[] loadRaw(FragmentId id) throws MdbException {
        return loadRawFromSnapshot(id, id.snapshot(), new HashSet<>());
    }

    private byte[] loadRawFromSnapshot(FragmentId id, String snapshot, Set<String> visited)
            throws MdbException {
        if (snapshot == null) snapshot = "";
        if (!visited.add(snapshot)) return null;

        String snapshotDir = snapshot.isBlank() ? "_live" : snapshot;
        Path snapRoot = basePath.resolve(snapshotDir);

        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(
                    snapRoot.resolve("_delta_meta.json"));
                byte[] raw = loadRawDirect(id, snapshotDir);
                if (raw != null) return raw;
                for (boolean sfrag : new boolean[]{true, false}) {
                    if (delta.isDeleted(relativeFragPath(id, sfrag))) return null;
                }
                FragmentId baseId = new FragmentId(delta.baseSnapshot(),
                    id.namespace(), id.table(), id.column(), id.fragmentId());
                return loadRawFromSnapshot(baseId, delta.baseSnapshot(), visited);
            } catch (IOException e) { /* fall through */ }
        }
        return loadRawDirect(id, snapshotDir);
    }

    private byte[] loadRawDirect(FragmentId id, String snapshotDir) throws MdbException {
        for (boolean sfrag : new boolean[]{true, false}) {
            Path target = basePath.resolve(snapshotDir)
                .resolve(id.namespace()).resolve(id.table())
                .resolve(id.column())
                .resolve(id.fragmentId() + (sfrag ? ".sfrag" : ".frag"));
            ReentrantReadWriteLock lock = lockFor(target.toString());
            lock.readLock().lock();
            try {
                if (!Files.exists(target)) continue;
                return Files.readAllBytes(target);
            } catch (IOException e) {
                throw new MdbStorageException("FileFragmentStore loadRaw failed: " + id.toPath(), e);
            } finally {
                lock.readLock().unlock();
            }
        }
        return null;
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        String snapshotDir = id.snapshot() == null || id.snapshot().isBlank() ? "_live" : id.snapshot();
        Path snapRoot = basePath.resolve(snapshotDir);

        // Delta snapshot: record deletion in deletions manifest instead of physically deleting
        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            Path metaFile = snapRoot.resolve("_delta_meta.json");
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(metaFile);
                for (boolean sfrag : new boolean[]{true, false}) {
                    delta = delta.withDeletion(relativeFragPath(id, sfrag));
                }
                delta.save(metaFile);
                // Also remove from PK index
                removePkEntry(id, snapshotDir);
                return;
            } catch (IOException e) {
                throw new MdbStorageException("Delta delete failed: " + id.toPath(), e);
            }
        }

        // Physical delete
        for (boolean sfrag : new boolean[]{true, false}) {
            Path target = resolveWithExt(id, sfrag);
            ReentrantReadWriteLock lock = lockFor(target.toString());
            lock.writeLock().lock();
            try {
                Files.deleteIfExists(target);
            } catch (IOException e) {
                throw new MdbStorageException("FileFragmentStore delete failed: " + id.toPath(), e);
            } finally {
                lock.writeLock().unlock();
            }
        }
        removePkEntry(id, snapshotDir);
    }

    private void removePkEntry(FragmentId id, String snapshotDir) {
        try {
            Path pkFile = basePath.resolve(snapshotDir)
                .resolve(id.namespace()).resolve(id.table()).resolve("_pkindex.json");
            if (Files.exists(pkFile)) {
                PrimaryKeyIndex pkIndex = PrimaryKeyIndex.load(pkFile);
                pkIndex.removeEntry(id.fragmentId());
                pkIndex.save(pkFile);
            }
        } catch (IOException ignored) {}
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        return existsInChain(id, id.snapshot(), new HashSet<>());
    }

    private boolean existsInChain(FragmentId id, String snapshot, Set<String> visited)
            throws MdbException {
        if (snapshot == null) snapshot = "";
        if (!visited.add(snapshot)) return false;
        String snapshotDir = snapshot.isBlank() ? "_live" : snapshot;
        Path snapRoot = basePath.resolve(snapshotDir);

        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(
                    snapRoot.resolve("_delta_meta.json"));
                if (Files.exists(resolveInDir(id, snapshotDir, true))
                        || Files.exists(resolveInDir(id, snapshotDir, false))) return true;
                for (boolean sfrag : new boolean[]{true, false}) {
                    if (delta.isDeleted(relativeFragPath(id, sfrag))) return false;
                }
                return existsInChain(id, delta.baseSnapshot(), visited);
            } catch (IOException e) { /* fall through */ }
        }
        return Files.exists(resolveInDir(id, snapshotDir, true))
            || Files.exists(resolveInDir(id, snapshotDir, false));
    }

    private Path resolveInDir(FragmentId id, String snapshotDir, boolean sfrag) {
        return basePath.resolve(snapshotDir)
            .resolve(id.namespace()).resolve(id.table())
            .resolve(id.column())
            .resolve(id.fragmentId() + (sfrag ? ".sfrag" : ".frag"));
    }

    // ── TableLockManager (lazily injected) ──────────────────────────────────────

    private TableLockManager tableLockManager = null;

    public void setTableLockManager(TableLockManager mgr) {
        this.tableLockManager = mgr;
    }

    // ── vacuum ─────────────────────────────────────────────────────────────────

    @Override
    public VacuumResult vacuum(VacuumRequest req) throws MdbException {
        long startMs = System.currentTimeMillis();
        String snap = req.snapshot() == null ? "" : req.snapshot();
        String snapshotDir = snap.isBlank() ? "_live" : snap;

        // 1. Resolve tables to vacuum
        List<String> targetTables = resolveVacuumTables(req, snapshotDir);

        // 2. Find tables in same namespace that have REFERENCE columns pointing to target tables
        Set<String> affectedRefTables = findReferringTables(snap, req.namespace(), targetTables, snapshotDir);

        // 3. Acquire write locks on all affected tables
        Set<String> allLocked = new LinkedHashSet<>(targetTables);
        allLocked.addAll(affectedRefTables);
        String ns = req.namespace() != null ? req.namespace() : "";
        TableLockManager mgr = tableLockManager;
        if (mgr != null) mgr.lockWriteAll(snap, ns, allLocked);
        try {
            return doVacuum(snap, snapshotDir, req.namespace(), targetTables, affectedRefTables, startMs);
        } finally {
            if (mgr != null) mgr.unlockWriteAll(snap, ns, allLocked);
        }
    }

    private List<String> resolveVacuumTables(VacuumRequest req, String snapshotDir) {
        return switch (req.scope()) {
            case TABLE -> req.tables() != null ? req.tables() : List.of();
            case TABLES -> req.tables() != null ? req.tables() : List.of();
            case NAMESPACE -> listTablesInNamespace(snapshotDir, req.namespace());
            case DB -> listAllTables(snapshotDir);
        };
    }

    private List<String> listTablesInNamespace(String snapshotDir, String namespace) {
        List<String> result = new ArrayList<>();
        if (namespace == null) return result;
        Path nsDir = basePath.resolve(snapshotDir).resolve(namespace);
        if (!Files.isDirectory(nsDir)) return result;
        try (var stream = Files.list(nsDir)) {
            stream.filter(Files::isDirectory)
                .map(p -> p.getFileName().toString())
                .filter(n -> !n.startsWith("_"))
                .forEach(result::add);
        } catch (IOException ignored) {}
        return result;
    }

    private List<String> listAllTables(String snapshotDir) {
        List<String> result = new ArrayList<>();
        Path snapRoot = basePath.resolve(snapshotDir);
        if (!Files.isDirectory(snapRoot)) return result;
        try (var nsStream = Files.list(snapRoot)) {
            nsStream.filter(Files::isDirectory)
                .filter(p -> !p.getFileName().toString().startsWith("_"))
                .forEach(nsDir -> {
                    try (var tblStream = Files.list(nsDir)) {
                        tblStream.filter(Files::isDirectory)
                            .filter(p -> !p.getFileName().toString().startsWith("_"))
                            .forEach(tblDir -> result.add(tblDir.getFileName().toString()));
                    } catch (IOException ignored) {}
                });
        } catch (IOException ignored) {}
        return result;
    }

    /**
     * Find tables in the same namespace that have REFERENCE columns pointing to any target table.
     */
    private Set<String> findReferringTables(String snap, String namespace,
                                             List<String> targetTables, String snapshotDir) {
        Set<String> result = new HashSet<>();
        if (namespace == null) return result;
        Set<String> targetSet = new HashSet<>(targetTables);

        List<String> allTables = listTablesInNamespace(snapshotDir, namespace);
        FileTableDescriptorStore tds = tableDescriptorStore();
        for (String table : allTables) {
            if (targetSet.contains(table)) continue;
            try {
                TableDescriptor td = tds.load(snap, namespace, table);
                if (td == null) continue;
                for (ColumnDescriptor col : td.columns()) {
                    if (col.type() == ColumnType.REFERENCE
                            && namespace.equals(col.referencedNamespace())
                            && targetSet.contains(col.referencedTable())) {
                        result.add(table);
                        break;
                    }
                }
            } catch (MdbException ignored) {}
        }
        return result;
    }

    private VacuumResult doVacuum(String snap, String snapshotDir, String namespace,
                                   List<String> targetTables, Set<String> affectedRefTables,
                                   long startMs) throws MdbException {
        long fragsBefore = 0, fragsAfter = 0, rowsBefore = 0, rowsAfter = 0, refsUpdated = 0;

        // Map: table -> (oldFragId -> newFragId)
        Map<String, Map<Long, Long>> remapByTable = new LinkedHashMap<>();

        FileTableDescriptorStore tds = tableDescriptorStore();

        for (String table : targetTables) {
            String ns = namespace != null ? namespace : inferNamespace(snapshotDir, table);
            if (ns == null) continue;

            // Collect all fragment IDs for all columns in this table
            Path tableDir = basePath.resolve(snapshotDir).resolve(ns).resolve(table);
            if (!Files.isDirectory(tableDir)) continue;

            // List columns
            List<String> columns = listColumns(tableDir);
            if (columns.isEmpty()) continue;

            // Collect fragment IDs per column
            Map<String, List<Long>> fragsByCol = new LinkedHashMap<>();
            for (String col : columns) {
                Path colDir = tableDir.resolve(col);
                List<Long> ids = listFragmentIds(colDir);
                Collections.sort(ids);
                fragsByCol.put(col, ids);
                fragsBefore += ids.size();
            }

            // Compute max fragment count across columns
            long maxFragId = fragsByCol.values().stream()
                .mapToLong(ids -> ids.isEmpty() ? 0 : ids.get(ids.size() - 1))
                .max().orElse(0);

            // Build remapping: assign new consecutive IDs starting from 1
            // Use the first column to determine the canonical fragment list
            List<Long> allFragIds = new ArrayList<>();
            for (List<Long> ids : fragsByCol.values()) {
                for (long id : ids) {
                    if (!allFragIds.contains(id)) allFragIds.add(id);
                }
            }
            Collections.sort(allFragIds);

            Map<Long, Long> remap = new LinkedHashMap<>();
            long newId = 1;
            for (long oldId : allFragIds) {
                if (oldId != newId) remap.put(oldId, newId);
                newId++;
            }

            fragsAfter += allFragIds.size();
            remapByTable.put(table, remap);

            if (remap.isEmpty()) continue; // no changes needed

            // Compact: for each column, rename fragment files
            for (String col : columns) {
                List<Long> ids = fragsByCol.getOrDefault(col, List.of());
                compactColumn(tableDir.resolve(col), ids, remap, snap, ns, table, col);
            }

            // Update PK index
            updatePkIndexAfterVacuum(snapshotDir, ns, table, remap);
        }

        // Fix references in referring tables
        for (String refTable : affectedRefTables) {
            String ns = namespace != null ? namespace : inferNamespace(snapshotDir, refTable);
            if (ns == null) continue;

            try {
                TableDescriptor td = tds.load(snap, ns, refTable);
                if (td == null) continue;
                Path tableDir = basePath.resolve(snapshotDir).resolve(ns).resolve(refTable);

                for (ColumnDescriptor col : td.columns()) {
                    if (col.type() != ColumnType.REFERENCE) continue;
                    String targetTable = col.referencedTable();
                    Map<Long, Long> remap = remapByTable.get(targetTable);
                    if (remap == null || remap.isEmpty()) continue;

                    // Update all fragments of this column
                    Path colDir = tableDir.resolve(col.name());
                    if (!Files.isDirectory(colDir)) continue;

                    List<Long> fragIds = listFragmentIds(colDir);
                    for (long fragId : fragIds) {
                        refsUpdated += fixupReferenceFragment(snap, ns, refTable, col, fragId, remap);
                    }
                }
            } catch (MdbException ignored) {}
        }

        long durationMs = System.currentTimeMillis() - startMs;
        return new VacuumResult(targetTables.size(), fragsBefore, fragsAfter,
            rowsBefore, rowsAfter, refsUpdated, 0, durationMs);
    }

    private String inferNamespace(String snapshotDir, String table) {
        Path snapRoot = basePath.resolve(snapshotDir);
        try (var nsStream = Files.list(snapRoot)) {
            return nsStream
                .filter(Files::isDirectory)
                .filter(p -> !p.getFileName().toString().startsWith("_"))
                .filter(nsDir -> Files.isDirectory(nsDir.resolve(table)))
                .map(p -> p.getFileName().toString())
                .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private List<String> listColumns(Path tableDir) {
        List<String> cols = new ArrayList<>();
        try (var stream = Files.list(tableDir)) {
            stream.filter(Files::isDirectory)
                .map(p -> p.getFileName().toString())
                .filter(n -> !n.startsWith("_"))
                .forEach(cols::add);
        } catch (IOException ignored) {}
        return cols;
    }

    private List<Long> listFragmentIds(Path colDir) {
        List<Long> ids = new ArrayList<>();
        if (!Files.isDirectory(colDir)) return ids;
        try (var stream = Files.list(colDir)) {
            stream.map(p -> p.getFileName().toString())
                .filter(n -> n.endsWith(".frag") || n.endsWith(".sfrag") || n.endsWith(".pfrag"))
                .forEach(name -> {
                    try {
                        long id = Long.parseLong(name.replaceAll("\\.(p?s?frag)$", ""));
                        if (!ids.contains(id)) ids.add(id);
                    } catch (NumberFormatException ignored) {}
                });
        } catch (IOException ignored) {}
        return ids;
    }

    private void compactColumn(Path colDir, List<Long> ids, Map<Long, Long> remap,
                                String snap, String ns, String table, String col) {
        // Process in two passes to avoid overwriting a source that is also a target
        // Pass 1: move files with changed IDs to temp names
        // Pass 2: rename temp names to final names
        for (long oldId : ids) {
            long newId = remap.getOrDefault(oldId, oldId);
            if (oldId == newId) continue;

            for (boolean sfrag : new boolean[]{true, false}) {
                String ext = sfrag ? ".sfrag" : ".frag";
                Path src = colDir.resolve(oldId + ext);
                if (!Files.exists(src)) continue;
                Path tmp = colDir.resolve(oldId + ext + ".vtmp");
                try {
                    Files.move(src, tmp, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException ignored) {}
            }
        }
        // Pass 2: rename vtmp to final
        for (long oldId : ids) {
            long newId = remap.getOrDefault(oldId, oldId);
            if (oldId == newId) continue;

            for (boolean sfrag : new boolean[]{true, false}) {
                String ext = sfrag ? ".sfrag" : ".frag";
                Path tmp = colDir.resolve(oldId + ext + ".vtmp");
                if (!Files.exists(tmp)) continue;
                Path dest = colDir.resolve(newId + ext);
                try {
                    Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {}
            }
        }
    }

    private void updatePkIndexAfterVacuum(String snapshotDir, String ns, String table,
                                           Map<Long, Long> remap) {
        Path pkFile = basePath.resolve(snapshotDir).resolve(ns).resolve(table)
                              .resolve("_pkindex.json");
        if (!Files.exists(pkFile)) return;
        try {
            PrimaryKeyIndex idx = PrimaryKeyIndex.load(pkFile);
            // Rebuild with remapped fragment IDs
            // We need to iterate all entries and remap their fragment IDs
            // PrimaryKeyIndex doesn't expose all entries directly, so we serialize/re-parse
            // Use a simple rebuild: re-save with updated entries
            rebuildPkIndex(idx, remap, pkFile);
        } catch (IOException ignored) {}
    }

    private void rebuildPkIndex(PrimaryKeyIndex idx, Map<Long, Long> remap, Path pkFile) throws IOException {
        // Load the raw JSON and remap fragmentId values
        String json = Files.readString(pkFile);
        // Simple string replacement of fragmentId values in the JSON
        // This is safe because our JSON format is well-known
        StringBuilder result = new StringBuilder(json);
        // Use PrimaryKeyIndex to rebuild properly
        // We don't have access to all entries from PrimaryKeyIndex directly,
        // so we do a raw JSON transformation
        String rebuilt = remapFragmentIdsInJson(json, remap);
        if (!rebuilt.equals(json)) {
            Path tmp = pkFile.resolveSibling(pkFile.getFileName() + ".tmp");
            Files.writeString(tmp, rebuilt);
            Files.move(tmp, pkFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String remapFragmentIdsInJson(String json, Map<Long, Long> remap) {
        if (remap.isEmpty()) return json;
        // Replace "fragmentId": N with the remapped value
        StringBuilder sb = new StringBuilder();
        int pos = 0;
        String marker = "\"fragmentId\":";
        while (pos < json.length()) {
            int idx = json.indexOf(marker, pos);
            if (idx < 0) {
                sb.append(json, pos, json.length());
                break;
            }
            sb.append(json, pos, idx + marker.length());
            int numStart = idx + marker.length();
            while (numStart < json.length() && json.charAt(numStart) == ' ') numStart++;
            int numEnd = numStart;
            while (numEnd < json.length() && Character.isDigit(json.charAt(numEnd))) numEnd++;
            if (numEnd > numStart) {
                try {
                    long oldId = Long.parseLong(json.substring(numStart, numEnd));
                    long newId = remap.getOrDefault(oldId, oldId);
                    sb.append(' ').append(newId);
                } catch (NumberFormatException e) {
                    sb.append(json, numStart, numEnd);
                }
                pos = numEnd;
            } else {
                pos = idx + marker.length();
            }
        }
        return sb.toString();
    }

    /**
     * Update REFERENCE column values in a fragment to remap old fragment IDs to new ones.
     * Returns the number of reference values updated.
     */
    private long fixupReferenceFragment(String snap, String ns, String table,
                                         ColumnDescriptor col, long fragId,
                                         Map<Long, Long> remap) {
        FragmentId fid = new FragmentId(snap, ns, table, col.name(), fragId);
        try {
            Fragment frag = load(fid);
            if (frag == null || !frag.isStructured()) return 0;

            byte[] data = frag.data();
            // REFERENCE is a fixed-size type (8 bytes), with optional rank prefix (2 bytes)
            // Entry: [flag(1)][rank_lo(1)][rank_hi(1)][value(8)] if indexed, else [flag(1)][value(8)]
            boolean indexed = col.indexed();
            int entrySize = indexed ? 1 + 2 + 8 : 1 + 8;
            int valOff = indexed ? 3 : 1;
            int n = data.length / entrySize;
            long updated = 0;
            boolean changed = false;

            byte[] newData = Arrays.copyOf(data, data.length);
            for (int i = 0; i < n; i++) {
                int off = i * entrySize;
                byte flag = newData[off];
                if (flag == 0 || flag == 1) continue; // NO_VALUE or NULL_VALUE

                // Read 8-byte long (big-endian comparable encoding)
                long encRef = 0;
                for (int b = 0; b < 8; b++) {
                    encRef = (encRef << 8) | (newData[off + valOff + b] & 0xFF);
                }
                // Decode from comparable encoding: XOR with Long.MIN_VALUE
                long ref = encRef ^ Long.MIN_VALUE;

                long oldFragId = ref >>> col.rowBits();
                long rowIdx = ref & col.maxRowIndex();
                Long newFragId = remap.get(oldFragId);
                if (newFragId != null) {
                    long newRef = (newFragId << col.rowBits()) | rowIdx;
                    long newEncRef = newRef ^ Long.MIN_VALUE;
                    for (int b = 0; b < 8; b++) {
                        newData[off + valOff + b] = (byte)(newEncRef >>> (56 - b * 8));
                    }
                    changed = true;
                    updated++;
                }
            }

            if (changed) {
                save(Fragment.structured(fid, newData, frag.meta()));
            }
            return updated;
        } catch (MdbException ignored) {
            return 0;
        }
    }

    // ── drop ──────────────────────────────────────────────────────────────────

    @Override
    public void drop(DropRequest req) throws MdbException {
        String snap = req.snapshot() == null ? "" : req.snapshot();
        String snapshotDir = snap.isBlank() ? "_live" : snap;
        String ns = req.namespace();
        String tbl = req.table();

        FileTableDescriptorStore tds = tableDescriptorStore();

        // Find all tables with REFERENCE columns pointing to this table
        Map<String, List<ColumnDescriptor>> incomingRefs = findIncomingReferences(snap, snapshotDir, ns, tbl, tds);

        if (!incomingRefs.isEmpty()) {
            // Check if all referring columns have cascadeDelete=true
            boolean allCascade = incomingRefs.values().stream()
                .flatMap(Collection::stream)
                .allMatch(ColumnDescriptor::cascadeDelete);

            if (!allCascade) {
                // Build a map for the exception
                Map<String, List<String>> refColNames = new LinkedHashMap<>();
                for (var entry : incomingRefs.entrySet()) {
                    List<String> colNames = entry.getValue().stream()
                        .map(ColumnDescriptor::name).toList();
                    refColNames.put(entry.getKey(), colNames);
                }
                throw new ReferentialIntegrityException(tbl, refColNames);
            }

            // Cascade: delete all fragments in referring tables' reference columns
            for (var entry : incomingRefs.entrySet()) {
                cascadeDeleteTable(snap, snapshotDir, ns, entry.getKey(), entry.getValue(), tbl, tds);
            }
        }

        // Lock and delete all fragments for the table
        TableLockManager mgr = tableLockManager;
        if (mgr != null) mgr.lockWrite(snap, ns, tbl);
        try {
            deleteAllFragmentsForTable(snapshotDir, ns, tbl);
            if (req.dropSchema()) deleteSchema(snap, ns, tbl, tds);
            deletePkIndexFile(snapshotDir, ns, tbl);
        } finally {
            if (mgr != null) mgr.unlockWrite(snap, ns, tbl);
        }
    }

    /**
     * Find all tables that have REFERENCE columns pointing to the given target table.
     */
    private Map<String, List<ColumnDescriptor>> findIncomingReferences(String snap, String snapshotDir,
                                                                         String ns, String tbl,
                                                                         FileTableDescriptorStore tds) {
        Map<String, List<ColumnDescriptor>> result = new LinkedHashMap<>();
        List<String> allTables = listTablesInNamespace(snapshotDir, ns);
        for (String table : allTables) {
            if (table.equals(tbl)) continue;
            try {
                TableDescriptor td = tds.load(snap, ns, table);
                if (td == null) continue;
                List<ColumnDescriptor> refs = td.columns().stream()
                    .filter(c -> c.type() == ColumnType.REFERENCE
                        && ns.equals(c.referencedNamespace())
                        && tbl.equals(c.referencedTable()))
                    .toList();
                if (!refs.isEmpty()) result.put(table, refs);
            } catch (MdbException ignored) {}
        }
        return result;
    }

    private void cascadeDeleteTable(String snap, String snapshotDir, String ns,
                                     String refTable, List<ColumnDescriptor> refCols,
                                     String targetTable, FileTableDescriptorStore tds) {
        // Delete all fragment files for each reference column in the referring table
        // (This marks the entire column data as deleted, effectively deleting those rows)
        Path tableDir = basePath.resolve(snapshotDir).resolve(ns).resolve(refTable);
        for (ColumnDescriptor col : refCols) {
            Path colDir = tableDir.resolve(col.name());
            if (!Files.isDirectory(colDir)) continue;
            List<Long> ids = listFragmentIds(colDir);
            for (long fragId : ids) {
                for (boolean sfrag : new boolean[]{true, false}) {
                    Path p = colDir.resolve(fragId + (sfrag ? ".sfrag" : ".frag"));
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                }
            }
        }
    }

    private void deleteAllFragmentsForTable(String snapshotDir, String ns, String tbl) {
        Path tableDir = basePath.resolve(snapshotDir).resolve(ns).resolve(tbl);
        if (!Files.isDirectory(tableDir)) return;
        List<String> cols = listColumns(tableDir);
        for (String col : cols) {
            Path colDir = tableDir.resolve(col);
            List<Long> ids = listFragmentIds(colDir);
            for (long fragId : ids) {
                for (boolean sfrag : new boolean[]{true, false}) {
                    Path p = colDir.resolve(fragId + (sfrag ? ".sfrag" : ".frag"));
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                }
            }
        }
    }

    private void deleteSchema(String snap, String ns, String tbl, FileTableDescriptorStore tds) {
        // Delete the _schema.json file
        String snapshotDir = snap.isBlank() ? "_live" : snap;
        Path schemaFile = basePath.resolve(snapshotDir).resolve(ns).resolve(tbl).resolve("_schema.json");
        try { Files.deleteIfExists(schemaFile); } catch (IOException ignored) {}
    }

    private void deletePkIndexFile(String snapshotDir, String ns, String tbl) {
        Path pkFile = basePath.resolve(snapshotDir).resolve(ns).resolve(tbl).resolve("_pkindex.json");
        try { Files.deleteIfExists(pkFile); } catch (IOException ignored) {}
    }

    // ── partial fragment merge ─────────────────────────────────────────────────

    /**
     * Merge a partial fragment into the existing full fragment for the same FragmentId.
     * The partial bytes are never stored on disk; the merged result replaces the full .sfrag.
     */
    private void savePartial(Fragment fragment) throws MdbException {
        FragmentId id = fragment.id();
        PartialFragmentDecoded decoded = PartialFragmentPayload.decode(fragment.data());
        PartialFragmentMeta pmeta = decoded.meta();

        // Load existing full fragment (may be null if no full exists yet)
        Fragment existingFull = load(id);
        byte[] fullData;
        StructuredFragmentMeta fullMeta;
        if (existingFull != null && existingFull.isStructured()) {
            fullData = existingFull.data();
            fullMeta = existingFull.meta();
        } else {
            // No existing full: synthesise an empty full of the right size
            fullData = buildEmptyFullData(pmeta);
            fullMeta = buildEmptyFullMeta(pmeta);
        }

        // Perform the merge: overwrite entries at the full row indices
        byte[] mergedData = mergePartialIntoFull(fullData, decoded, fullMeta);

        // Build updated meta from merged data
        StructuredFragmentMeta mergedMeta = new StructuredFragmentMeta(
            fullMeta.minValue(), fullMeta.maxValue(),
            fullMeta.countAll(), fullMeta.countInserted(),
            fullMeta.countModified() + pmeta.partialCount(),
            fullMeta.countDeleted(), fullMeta.countUpserted(),
            pmeta.state(), pmeta.lastChangeMs(),
            rebuildRowFlags(fullMeta, pmeta, (int) pmeta.fullRowCount()),
            fullMeta.nextRowIndex());

        // Encode and write the merged result as a full .sfrag
        byte[] encoded = StructuredPayload.encode(mergedMeta, mergedData);
        Fragment mergedFragment = Fragment.uncompressed(id, encoded);

        // Delegate to the normal structured save path (bypassing partial check)
        saveEncoded(id, encoded);
    }

    /** Write pre-encoded bytes to the .sfrag file atomically. */
    private void saveEncoded(FragmentId id, byte[] data) throws MdbException {
        String snapshotDir = id.snapshot() == null || id.snapshot().isBlank() ? "_live" : id.snapshot();
        Path target = basePath.resolve(snapshotDir)
            .resolve(id.namespace()).resolve(id.table())
            .resolve(id.column())
            .resolve(id.fragmentId() + ".sfrag");
        ReentrantReadWriteLock lock = lockFor(target.toString());
        lock.writeLock().lock();
        try {
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, data);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new MdbStorageException("FileFragmentStore saveEncoded failed: " + id.toPath(), e);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Merge partial-fragment entries into the full-fragment data buffer.
     * For each partial entry i, replaces the entry at fullData[rowIndex[i]] with partial[i].
     * Entry size is inferred from flag-byte structure (variable-length not supported here;
     * for variable columns the merge is a no-op that returns fullData unchanged).
     *
     * @param fullData  flat entry array for the full fragment (fixed-size entries only)
     * @param partial   decoded partial fragment
     * @param fullMeta  metadata of the full fragment (used to derive entry size via countAll)
     * @return merged data bytes
     */
    public static byte[] mergePartialIntoFull(byte[] fullData,
                                               PartialFragmentDecoded partial,
                                               StructuredFragmentMeta fullMeta) {
        PartialFragmentMeta pmeta = partial.meta();
        int[] rowIndex = pmeta.rowIndex();
        byte[] partialData = partial.data();
        int partialCount = (int) pmeta.partialCount();
        int fullRowCount = (int) pmeta.fullRowCount();

        if (partialCount == 0 || fullRowCount == 0) return fullData;

        // Infer entry size from fullData length and fullRowCount
        // This only works for fixed-size columns. For variable-length we fall back.
        if (fullData.length == 0 || (fullData.length % fullRowCount) != 0) {
            // Variable-length or unknown layout — fall back to full replacement.
            return partialData;
        }
        int entrySize = fullData.length / fullRowCount;
        if (partialData.length != partialCount * entrySize) {
            // Mismatch — fall back
            return partialData;
        }

        byte[] merged = Arrays.copyOf(fullData, fullData.length);
        for (int i = 0; i < partialCount; i++) {
            int fullRow = rowIndex[i];
            if (fullRow < 0 || fullRow >= fullRowCount) continue;
            int srcOff = i * entrySize;
            int dstOff = fullRow * entrySize;
            System.arraycopy(partialData, srcOff, merged, dstOff, entrySize);
        }
        return merged;
    }

    /** Build an empty full data array: all entries are NO_VALUE zeros. */
    private static byte[] buildEmptyFullData(PartialFragmentMeta pmeta) {
        // We don't know the entry size without a descriptor, so we can't allocate.
        // Return empty; mergePartialIntoFull will fall back to partialData.
        return new byte[0];
    }

    /** Build placeholder meta for an empty full fragment. */
    private static StructuredFragmentMeta buildEmptyFullMeta(PartialFragmentMeta pmeta) {
        return new StructuredFragmentMeta(
            new byte[0], new byte[0],
            pmeta.fullRowCount(), 0L, 0L, 0L, 0L,
            pmeta.state(), pmeta.lastChangeMs(),
            null, 0L);
    }

    /** Rebuild rowFlags for the merged full, applying partial row nibbles at their positions. */
    private static byte[] rebuildRowFlags(StructuredFragmentMeta fullMeta,
                                           PartialFragmentMeta pmeta,
                                           int fullRowCount) {
        int flagBytes = (fullRowCount + 1) / 2;
        byte[] flags = new byte[flagBytes];

        // Copy existing row flags
        if (fullMeta.rowFlags() != null) {
            System.arraycopy(fullMeta.rowFlags(), 0, flags, 0,
                Math.min(fullMeta.rowFlags().length, flags.length));
        }

        // Apply partial row flags
        if (pmeta.rowFlags() != null) {
            for (int i = 0; i < (int) pmeta.partialCount(); i++) {
                int fullRow = pmeta.rowIndex()[i];
                int nibble = 0;
                int byteIdx = i / 2;
                if (byteIdx < pmeta.rowFlags().length) {
                    nibble = (i % 2 == 0)
                        ? (pmeta.rowFlags()[byteIdx] & 0x0F)
                        : ((pmeta.rowFlags()[byteIdx] >> 4) & 0x0F);
                }
                if (fullRow >= 0 && fullRow < fullRowCount) {
                    StructuredFragmentMeta.setRowFlag(flags, fullRow, nibble);
                }
            }
        }
        return flags;
    }

    // ── close ──────────────────────────────────────────────────────────────────

    @Override
    public void close() {}

    /**
     * Search structured (.sfrag) fragments for matching min/max values.
     * Returns a sorted list of matching fragment IDs.
     */
    @Override
    public List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        if (req.columns().isEmpty()) return List.of();

        String snapshotDir = (req.snapshot() == null || req.snapshot().isBlank()) ? "_live" : req.snapshot();
        Path tableDir = basePath.resolve(snapshotDir)
                                .resolve(req.namespace())
                                .resolve(req.table());

        // Compute candidates for first column
        List<Long> candidates = searchColumn(tableDir.resolve(req.columns().get(0)),
                req.op(), req.value1(), req.value2());

        // Intersect with remaining columns
        for (int ci = 1; ci < req.columns().size(); ci++) {
            List<Long> colResult = searchColumn(tableDir.resolve(req.columns().get(ci)),
                    req.op(), req.value1(), req.value2());
            Set<Long> colSet = new HashSet<>(colResult);
            candidates.removeIf(id -> !colSet.contains(id));
        }

        Collections.sort(candidates);
        return candidates;
    }

    private List<Long> searchColumn(Path colDir, FragmentSearchOp op,
                                     byte[] value1, byte[] value2) {
        List<Long> result = new ArrayList<>();
        if (!Files.isDirectory(colDir)) return result;
        try (var iter = Files.newDirectoryStream(colDir, "*.sfrag")) {
            for (Path p : iter) {
                String fname = p.getFileName().toString();
                try {
                    long fragId = Long.parseLong(fname.replace(".sfrag", ""));
                    byte[][] minMax = readMinMax(p);
                    if (minMax != null) {
                        byte[] fMin = minMax[0];
                        byte[] fMax = minMax[1];
                        if (matchOp(op, fMin, fMax, value1, value2)) {
                            result.add(fragId);
                        }
                    }
                } catch (NumberFormatException ignored) {}
            }
        } catch (IOException ignored) {}
        return result;
    }

    /** Read min and max from a .sfrag file header without full decode. */
    private static byte[][] readMinMax(Path path) {
        try {
            byte[] data = Files.readAllBytes(path);
            if (!StructuredPayload.isStructured(data)) return null;
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buf.getLong(); // magic
            int headerSize = buf.getInt(); // headerSize
            int minSize = buf.getInt();
            byte[] minVal = new byte[minSize];
            buf.get(minVal);
            int maxSize = buf.getInt();
            byte[] maxVal = new byte[maxSize];
            buf.get(maxVal);
            return new byte[][]{minVal, maxVal};
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean matchOp(FragmentSearchOp op, byte[] fMin, byte[] fMax,
                                    byte[] v1, byte[] v2) {
        return switch (op) {
            case BELOW          -> Arrays.compareUnsigned(fMax, v1) < 0;
            case BELOW_OR_EQUAL -> Arrays.compareUnsigned(fMax, v1) <= 0;
            case CONTAINING     -> Arrays.compareUnsigned(fMin, v1) <= 0 && Arrays.compareUnsigned(v1, fMax) <= 0;
            case IN_RANGE       -> Arrays.compareUnsigned(fMin, v2) <= 0 && Arrays.compareUnsigned(v1, fMax) <= 0;
            case ABOVE_OR_EQUAL -> Arrays.compareUnsigned(fMin, v1) >= 0;
            case ABOVE          -> Arrays.compareUnsigned(fMin, v1) > 0;
            case OUT_OF_RANGE   -> !(Arrays.compareUnsigned(fMin, v2) <= 0 && Arrays.compareUnsigned(v1, fMax) <= 0);
        };
    }

    /**
     * List all effective fragment IDs for the given snapshot.
     * For delta snapshots, walks the full chain, unions all fragments, and subtracts deletions.
     */
    public Set<FragmentId> listFragmentsInSnapshot(String snapshot) {
        return listEffectiveFragments(snapshot, new HashSet<>(), new HashSet<>());
    }

    private Set<FragmentId> listEffectiveFragments(String snapshot,
                                                    Set<String> seenSnapshots,
                                                    Set<String> deleted) {
        if (snapshot == null) snapshot = "";
        if (!seenSnapshots.add(snapshot)) return Set.of();

        String snapshotDir = snapshot.isBlank() ? "_live" : snapshot;
        Path snapRoot = basePath.resolve(snapshotDir);
        if (!Files.exists(snapRoot)) return Set.of();

        Set<FragmentId> result = new HashSet<>();

        // Collect deletions from this snapshot if it's a delta
        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(
                    snapRoot.resolve("_delta_meta.json"));
                deleted.addAll(delta.deletions());
                // Get direct fragments in this delta
                result.addAll(listDirectFragments(snapshot, snapshotDir, snapRoot));
                // Recurse to base
                result.addAll(listEffectiveFragments(delta.baseSnapshot(), seenSnapshots, deleted));
            } catch (IOException ignored) {
                result.addAll(listDirectFragments(snapshot, snapshotDir, snapRoot));
            }
        } else {
            result.addAll(listDirectFragments(snapshot, snapshotDir, snapRoot));
        }

        // Remove deleted
        result.removeIf(id -> {
            for (boolean sfrag : new boolean[]{true, false}) {
                if (deleted.contains(relativeFragPath(id, sfrag))) return true;
            }
            return false;
        });
        return result;
    }

    private Set<FragmentId> listDirectFragments(String snapshot, String snapshotDir, Path snapRoot) {
        Set<FragmentId> result = new HashSet<>();
        try (var walker = Files.walk(snapRoot)) {
            walker.filter(p -> {
                String s = p.toString();
                return s.endsWith(".frag") || s.endsWith(".sfrag") || s.endsWith(".pfrag");
            }).forEach(p -> {
                Path rel = snapRoot.relativize(p);
                if (rel.getNameCount() == 4) {
                    String ns = rel.getName(0).toString();
                    String tbl = rel.getName(1).toString();
                    String col = rel.getName(2).toString();
                    String fname = rel.getName(3).toString();
                    try {
                        long fragId = Long.parseLong(fname.replaceAll("\\.(p?s?frag)$", ""));
                        result.add(new FragmentId(snapshot, ns, tbl, col, fragId));
                    } catch (NumberFormatException ignored) {}
                }
            });
        } catch (IOException ignored) {}
        return result;
    }

    // ── searchRows ────────────────────────────────────────────────────────────

    @Override
    public SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        // Step 1: find matching fragment IDs via fragment-level search
        List<Long> fragmentIds = searchFragments(req);

        FileTableDescriptorStore tds = tableDescriptorStore();
        String searchCol = req.columns().isEmpty() ? null : req.columns().get(0);
        ColumnDescriptor searchDesc = null;
        try {
            if (searchCol != null) {
                TableDescriptor td = tds.load(req.snapshot(), req.namespace(), req.table());
                if (td != null) searchDesc = td.column(searchCol);
            }
        } catch (Exception ignored) {}

        List<RowResult> rows = new ArrayList<>();

        for (long fragId : fragmentIds) {
            FragmentId fid = new FragmentId(req.snapshot(), req.namespace(), req.table(),
                searchCol != null ? searchCol : "", fragId);
            Fragment frag = load(fid);
            if (frag == null || !frag.isStructured()) continue;
            byte[] data = frag.data();

            List<Integer> matchingRows;
            if (searchDesc != null && searchDesc.indexed()
                    && (searchDesc.type() != ColumnType.TEXT)
                    && (searchDesc.type() != ColumnType.BYTE_ARRAY)) {
                // Indexed fast path
                matchingRows = ColumnValueCodec.searchFixedIndexed(data, searchDesc,
                    req.value1(), req.value2(), req.op());
            } else {
                // Linear scan
                matchingRows = linearScanRows(data, searchDesc, req.op(), req.value1(), req.value2());
            }

            for (int rowIdx : matchingRows) {
                Map<String, byte[]> colValues = new LinkedHashMap<>();
                if (req.resultColumns() != null) {
                    for (String colName : req.resultColumns()) {
                        FragmentId colFid = new FragmentId(req.snapshot(), req.namespace(),
                            req.table(), colName, fragId);
                        Fragment colFrag = load(colFid);
                        if (colFrag != null && colFrag.isStructured()) {
                            byte[] colData = colFrag.data();
                            ColumnDescriptor colDesc = null;
                            try {
                                TableDescriptor td = tds.load(req.snapshot(), req.namespace(), req.table());
                                if (td != null) colDesc = td.column(colName);
                            } catch (Exception ignored) {}
                            byte[] enc = extractRowValue(colData, colDesc, rowIdx);
                            if (enc != null) colValues.put(colName, enc);
                        }
                    }
                }
                rows.add(new RowResult(fragId, rowIdx, colValues));
            }
        }

        return SearchResult.done(rows);
    }

    private List<Integer> linearScanRows(byte[] data, ColumnDescriptor desc,
                                          FragmentSearchOp op, byte[] v1, byte[] v2) {
        List<Integer> result = new ArrayList<>();
        if (desc == null) return result;
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY || desc.type() == ColumnType.DECIMAL;
        if (variable) return result; // variable scan not implemented

        int valueSize = ColumnValueCodec.fixedValueSize(desc.type());
        int entrySize = desc.indexed() ? 1 + 2 + valueSize : 1 + valueSize;
        int n = data.length / entrySize;
        int valOff = desc.indexed() ? 3 : 1;

        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            byte flag = data[off];
            if (flag == 0 || flag == 1) continue;
            byte[] enc = Arrays.copyOfRange(data, off + valOff, off + valOff + valueSize);
            if (matchFragOp(op, enc, v1, v2)) result.add(i);
        }
        return result;
    }

    private byte[] extractRowValue(byte[] data, ColumnDescriptor desc, int rowIdx) {
        if (desc == null) return null;
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY || desc.type() == ColumnType.DECIMAL;
        if (variable) return null;
        int valueSize = ColumnValueCodec.fixedValueSize(desc.type());
        int entrySize = desc.indexed() ? 1 + 2 + valueSize : 1 + valueSize;
        int off = rowIdx * entrySize;
        if (off + entrySize > data.length) return null;
        byte flag = data[off];
        if (flag == 0 || flag == 1) return null;
        int valOff = desc.indexed() ? 3 : 1;
        return Arrays.copyOfRange(data, off + valOff, off + valOff + valueSize);
    }

    private boolean matchFragOp(FragmentSearchOp op, byte[] enc, byte[] v1, byte[] v2) {
        return switch (op) {
            case CONTAINING     -> Arrays.compareUnsigned(enc, v1) == 0;
            case IN_RANGE       -> Arrays.compareUnsigned(enc, v1) >= 0
                                && Arrays.compareUnsigned(enc, v2) <= 0;
            case ABOVE_OR_EQUAL -> Arrays.compareUnsigned(enc, v1) >= 0;
            case ABOVE          -> Arrays.compareUnsigned(enc, v1) > 0;
            case BELOW_OR_EQUAL -> Arrays.compareUnsigned(enc, v1) <= 0;
            case BELOW          -> Arrays.compareUnsigned(enc, v1) < 0;
            default             -> false;
        };
    }

    // ── lookupByPrimaryKey ────────────────────────────────────────────────────

    @Override
    public RowLocation lookupByPrimaryKey(String snapshot, String namespace, String table,
                                           List<byte[]> keyValues) throws MdbException {
        String snapshotDir = snapshot == null || snapshot.isBlank() ? "_live" : snapshot;
        Path pkFile = basePath.resolve(snapshotDir).resolve(namespace).resolve(table)
                               .resolve("_pkindex.json");
        if (!Files.exists(pkFile)) return null;
        try {
            PrimaryKeyIndex idx = PrimaryKeyIndex.load(pkFile);
            List<String> hexKeys = keyValues.stream().map(FileFragmentStore::toHex).toList();
            return idx.lookup(hexKeys)
                      .map(e -> new RowLocation(e.fragmentId(), e.rowIndex()))
                      .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    // ── materializeSnapshot ───────────────────────────────────────────────────

    @Override
    public void materializeSnapshot(String sourceSnapshot, String targetSnapshot) throws MdbException {
        // Collect all effective fragments from the source delta chain
        Set<FragmentId> effective = listFragmentsInSnapshot(sourceSnapshot);
        String targetDir = targetSnapshot == null || targetSnapshot.isBlank() ? "_live" : targetSnapshot;
        Path targetRoot = basePath.resolve(targetDir);

        try {
            Files.createDirectories(targetRoot);
            for (FragmentId fid : effective) {
                // Load raw from the source chain
                byte[] raw = loadRaw(fid);
                if (raw == null) continue;
                // Write to target
                boolean sfrag = StructuredPayload.isStructured(raw);
                Path dest = targetRoot.resolve(fid.namespace()).resolve(fid.table())
                    .resolve(fid.column())
                    .resolve(fid.fragmentId() + (sfrag ? ".sfrag" : ".frag"));
                Files.createDirectories(dest.getParent());
                Files.write(dest, raw);
            }
            // Copy _schema.json files
            copySchemaAndIndexFiles(sourceSnapshot, targetRoot);
            // Write _snapshot_meta.json
            Path meta = targetRoot.resolve("_snapshot_meta.json");
            Files.writeString(meta, "{\"type\":\"materialized\",\"source\":\""
                + sourceSnapshot + "\",\"createdMs\":" + System.currentTimeMillis() + "}\n");
        } catch (IOException e) {
            throw new MdbStorageException("materializeSnapshot failed", e);
        }
    }

    private void copySchemaAndIndexFiles(String sourceSnapshot, Path targetRoot) throws IOException {
        // Walk source chain to collect all schema/pkindex files
        Set<String> seen = new HashSet<>();
        copySchemaFromChain(sourceSnapshot, targetRoot, seen, new HashSet<>());
    }

    private void copySchemaFromChain(String snapshot, Path targetRoot,
                                      Set<String> copiedPaths, Set<String> visited) throws IOException {
        if (snapshot == null) snapshot = "";
        if (!visited.add(snapshot)) return;
        String snapshotDir = snapshot.isBlank() ? "_live" : snapshot;
        Path snapRoot = basePath.resolve(snapshotDir);
        if (!Files.exists(snapRoot)) return;

        // Walk for _schema.json and _pkindex.json
        try (var walker = Files.walk(snapRoot)) {
            walker.filter(p -> {
                String name = p.getFileName().toString();
                return name.equals("_schema.json") || name.equals("_pkindex.json");
            }).forEach(p -> {
                Path rel = snapRoot.relativize(p);
                String relStr = rel.toString();
                if (!copiedPaths.contains(relStr)) {
                    copiedPaths.add(relStr);
                    try {
                        Path dest = targetRoot.resolve(rel);
                        Files.createDirectories(dest.getParent());
                        Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) {}
                }
            });
        }

        // Recurse to base if delta
        if (DeltaSnapshotDescriptor.isDelta(snapRoot)) {
            try {
                DeltaSnapshotDescriptor delta = DeltaSnapshotDescriptor.load(
                    snapRoot.resolve("_delta_meta.json"));
                copySchemaFromChain(delta.baseSnapshot(), targetRoot, copiedPaths, visited);
            } catch (IOException ignored) {}
        }
    }

    // ── delta commit ──────────────────────────────────────────────────────────

    /**
     * Create a delta snapshot from a tx snapshot.
     *
     * <p>Creates {@code _delta_<uuid8>_of_<targetSnapshot>} directory, copies only the
     * changed fragments there, and writes {@code _delta_meta.json}.
     *
     * @param txSnapshot     the tx snapshot containing changed fragments
     * @param targetSnapshot the base snapshot for the delta (e.g. "_live")
     * @return the name of the new delta snapshot directory (relative to basePath)
     */
    public String commitDelta(String txSnapshot, String targetSnapshot) throws MdbException {
        String uuid8 = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String deltaName = "_delta_" + uuid8 + "_of_" + targetSnapshot;
        Path deltaRoot = basePath.resolve(deltaName);

        try {
            Files.createDirectories(deltaRoot);
            // Copy all fragments from tx snapshot to delta
            Set<FragmentId> txFragments = listDirectFragments(txSnapshot,
                txSnapshot.isBlank() ? "_live" : txSnapshot,
                basePath.resolve(txSnapshot.isBlank() ? "_live" : txSnapshot));
            for (FragmentId fid : txFragments) {
                byte[] raw = loadRawDirect(fid, txSnapshot.isBlank() ? "_live" : txSnapshot);
                if (raw == null) continue;
                boolean sfrag = StructuredPayload.isStructured(raw);
                Path dest = deltaRoot.resolve(fid.namespace()).resolve(fid.table())
                    .resolve(fid.column())
                    .resolve(fid.fragmentId() + (sfrag ? ".sfrag" : ".frag"));
                Files.createDirectories(dest.getParent());
                Files.write(dest, raw);
            }
            // Write delta meta
            DeltaSnapshotDescriptor meta = new DeltaSnapshotDescriptor(
                targetSnapshot, System.currentTimeMillis(), Set.of());
            meta.save(deltaRoot.resolve("_delta_meta.json"));
            return deltaName;
        } catch (IOException e) {
            throw new MdbStorageException("commitDelta failed", e);
        }
    }

    /** Returns a {@link FileTableDescriptorStore} co-located with this fragment store. */
    public FileTableDescriptorStore tableDescriptorStore() {
        return new FileTableDescriptorStore(basePath);
    }

    // ── hex helpers ────────────────────────────────────────────────────────────

    static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private Path resolveWithExt(FragmentId id, boolean sfrag) {
        String snapshotPart = id.snapshot().isBlank() ? "_live" : id.snapshot();
        String fname = id.fragmentId() + (sfrag ? ".sfrag" : ".frag");
        return basePath.resolve(snapshotPart)
                       .resolve(id.namespace())
                       .resolve(id.table())
                       .resolve(id.column())
                       .resolve(fname);
    }

    private static ReentrantReadWriteLock lockFor(String path) {
        return LOCKS.computeIfAbsent(path, k -> new ReentrantReadWriteLock());
    }
}
