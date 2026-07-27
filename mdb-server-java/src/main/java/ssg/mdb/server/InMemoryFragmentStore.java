package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.core.ColumnValueCodec;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/**
 * Fully in-process, zero-IPC {@link FragmentStore} backed by {@link ConcurrentHashMap}.
 *
 * <p>No files, no sockets, no shared memory. Supports the complete {@link FragmentStore}
 * API including delta chain, vacuum, drop, cascade, PK index, indexed search, rank prefix
 * encoding, and snapshot materialization.
 *
 * <p>Intended for unit tests, integration tests, and benchmarks where persistence is not needed.
 * Eliminates all IPC overhead and represents the theoretical performance ceiling.
 */
public final class InMemoryFragmentStore implements FragmentStore {

    // ── Storage maps ──────────────────────────────────────────────────────────

    /** key: "snapshot/ns/table/col/fragId" → Fragment */
    private final ConcurrentHashMap<String, Fragment> fragments = new ConcurrentHashMap<>();

    /** key: "snapshot/ns/table" → TableDescriptor */
    private final ConcurrentHashMap<String, TableDescriptor> schemas = new ConcurrentHashMap<>();

    /** key: "snapshot/ns/table" → InMemPkIndex */
    private final ConcurrentHashMap<String, InMemPkIndex> pkIndexes = new ConcurrentHashMap<>();

    /** key: snapshot name → InMemDeltaMeta */
    private final ConcurrentHashMap<String, InMemDeltaMeta> deltaChain = new ConcurrentHashMap<>();

    private final TableLockManager lockManager = new TableLockManager();

    // ── Inner record types ────────────────────────────────────────────────────

    private record InMemDeltaMeta(String baseSnapshot, Set<String> deletions) {
        InMemDeltaMeta {
            deletions = Collections.unmodifiableSet(new LinkedHashSet<>(deletions));
        }

        boolean isDeleted(String key) { return deletions.contains(key); }

        InMemDeltaMeta withDeletion(String key) {
            Set<String> next = new LinkedHashSet<>(deletions);
            next.add(key);
            return new InMemDeltaMeta(baseSnapshot, next);
        }

        InMemDeltaMeta withoutDeletion(String key) {
            Set<String> next = new LinkedHashSet<>(deletions);
            next.remove(key);
            return new InMemDeltaMeta(baseSnapshot, next);
        }
    }

    private static final class InMemPkIndex {
        // key = joined hex strings → Entry
        final Map<String, PrimaryKeyIndex.Entry> entries = new ConcurrentHashMap<>();

        void add(List<String> hexKey, long fragmentId, long rowIndex) {
            entries.put(String.join(" ", hexKey), new PrimaryKeyIndex.Entry(hexKey, fragmentId, rowIndex));
        }

        void removeByFragmentId(long fragmentId) {
            entries.values().removeIf(e -> e.fragmentId() == fragmentId);
        }

        Optional<PrimaryKeyIndex.Entry> lookup(List<String> hexKey) {
            return Optional.ofNullable(entries.get(String.join(" ", hexKey)));
        }

        void remapFragmentIds(Map<Long, Long> remap) {
            List<Map.Entry<String, PrimaryKeyIndex.Entry>> toRemap = entries.entrySet().stream()
                .filter(e -> remap.containsKey(e.getValue().fragmentId()))
                .collect(Collectors.toList());
            for (var e : toRemap) {
                PrimaryKeyIndex.Entry old = e.getValue();
                long newId = remap.get(old.fragmentId());
                entries.put(e.getKey(), new PrimaryKeyIndex.Entry(old.key(), newId, old.rowIndex()));
            }
        }
    }

    // ── Key helpers ───────────────────────────────────────────────────────────

    private static String fragKey(FragmentId id) {
        String snap = snap(id.snapshot());
        return snap + "/" + id.namespace() + "/" + id.table() + "/" + id.column() + "/" + id.fragmentId();
    }

    private static String tableKey(String snapshot, String ns, String table) {
        return snap(snapshot) + "/" + ns + "/" + table;
    }

    private static String snap(String snapshot) {
        return (snapshot == null || snapshot.isBlank()) ? "_live" : snapshot;
    }

    private static String deletionKey(FragmentId id) {
        // relative path style: ns/table/col/fragId (same pattern as FileFragmentStore)
        return id.namespace() + "/" + id.table() + "/" + id.column() + "/" + id.fragmentId();
    }

    static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    // ── save ─────────────────────────────────────────────────────────────────

    @Override
    public void save(Fragment fragment) throws MdbException {
        FragmentId id = fragment.id();
        String snap = snap(id.snapshot());

        Fragment toStore = fragment;
        if (fragment.isStructured()) {
            // Apply rank prefixes if column is indexed
            byte[] transformed = maybeAddRankPrefixes(fragment);
            if (transformed != fragment.data()) {
                toStore = Fragment.structured(id, transformed, fragment.meta());
            }
        }

        // If delta snapshot, remove from deletions set if previously deleted
        InMemDeltaMeta delta = deltaChain.get(snap);
        if (delta != null) {
            String delKey = deletionKey(id);
            if (delta.isDeleted(delKey)) {
                deltaChain.put(snap, delta.withoutDeletion(delKey));
            }
        }

        fragments.put(fragKey(id), toStore);

        // Update PK index for unique / compositeUnique columns
        if (fragment.isStructured()) {
            updatePkIndex(id, toStore);
        }
    }

    private byte[] maybeAddRankPrefixes(Fragment fragment) {
        if (!fragment.isStructured()) return fragment.data();
        FragmentId id = fragment.id();
        TableDescriptor td = schemas.get(tableKey(id.snapshot(), id.namespace(), id.table()));
        if (td == null) return fragment.data();
        ColumnDescriptor desc = td.column(id.column());
        if (desc == null || !desc.indexed()) return fragment.data();

        try {
            boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY;
            if (variable) {
                return ColumnValueCodec.addRankPrefixesVariable(fragment.data(), desc);
            } else {
                return ColumnValueCodec.addRankPrefixesFixed(fragment.data(), desc);
            }
        } catch (Exception ignored) {
            return fragment.data();
        }
    }

    private void updatePkIndex(FragmentId id, Fragment fragment) {
        TableDescriptor td = schemas.get(tableKey(id.snapshot(), id.namespace(), id.table()));
        if (td == null) return;
        ColumnDescriptor desc = td.column(id.column());
        if (desc == null || (!desc.unique() && !desc.compositeUnique())) return;

        String pkKey = tableKey(id.snapshot(), id.namespace(), id.table());
        InMemPkIndex idx = pkIndexes.computeIfAbsent(pkKey, k -> new InMemPkIndex());
        idx.removeByFragmentId(id.fragmentId());

        byte[] data = fragment.data();
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY;
        if (!variable) {
            int valueSize = ColumnValueCodec.fixedValueSize(desc.type());
            int entrySize = 1 + valueSize;
            int n = data.length / entrySize;
            for (int row = 0; row < n; row++) {
                int off = row * entrySize;
                byte flag = data[off];
                if (flag == 0 || flag == 1) continue;
                byte[] enc = Arrays.copyOfRange(data, off + 1, off + 1 + valueSize);
                idx.add(List.of(toHex(enc)), id.fragmentId(), row);
            }
        }
    }

    // ── load ─────────────────────────────────────────────────────────────────

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        return loadFromSnapshot(id, id.snapshot(), new HashSet<>());
    }

    private Fragment loadFromSnapshot(FragmentId id, String snapshot, Set<String> visited) {
        String snap = snap(snapshot);
        if (!visited.add(snap)) return null;

        // Try direct lookup first
        FragmentId snappedId = new FragmentId(snapshot, id.namespace(), id.table(), id.column(), id.fragmentId());
        Fragment f = fragments.get(fragKey(snappedId));
        if (f != null) return f;

        // Check delta chain
        InMemDeltaMeta delta = deltaChain.get(snap);
        if (delta != null) {
            // Check deletions
            if (delta.isDeleted(deletionKey(id))) return null;
            // Recurse to base
            return loadFromSnapshot(id, delta.baseSnapshot(), visited);
        }

        return null;
    }

    // ── delete ────────────────────────────────────────────────────────────────

    @Override
    public void delete(FragmentId id) throws MdbException {
        String snap = snap(id.snapshot());
        InMemDeltaMeta delta = deltaChain.get(snap);

        if (delta != null) {
            // Record as deletion in delta
            deltaChain.put(snap, delta.withDeletion(deletionKey(id)));
        } else {
            fragments.remove(fragKey(id));
        }

        // Remove from PK index
        String pkKey = tableKey(id.snapshot(), id.namespace(), id.table());
        InMemPkIndex idx = pkIndexes.get(pkKey);
        if (idx != null) idx.removeByFragmentId(id.fragmentId());
    }

    // ── exists ────────────────────────────────────────────────────────────────

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        return existsInChain(id, id.snapshot(), new HashSet<>());
    }

    private boolean existsInChain(FragmentId id, String snapshot, Set<String> visited) {
        String snap = snap(snapshot);
        if (!visited.add(snap)) return false;

        FragmentId snappedId = new FragmentId(snapshot, id.namespace(), id.table(), id.column(), id.fragmentId());
        if (fragments.containsKey(fragKey(snappedId))) return true;

        InMemDeltaMeta delta = deltaChain.get(snap);
        if (delta != null) {
            if (delta.isDeleted(deletionKey(id))) return false;
            return existsInChain(id, delta.baseSnapshot(), visited);
        }

        return false;
    }

    // ── searchFragments ───────────────────────────────────────────────────────

    @Override
    public List<Long> searchFragments(FragmentSearchRequest req) throws MdbException {
        if (req.columns().isEmpty()) return List.of();

        String snap = snap(req.snapshot());
        String prefix = snap + "/" + req.namespace() + "/" + req.table() + "/" + req.columns().get(0) + "/";

        Set<Long> candidates = new LinkedHashSet<>();
        for (Map.Entry<String, Fragment> entry : fragments.entrySet()) {
            if (!entry.getKey().startsWith(prefix)) continue;
            Fragment frag = entry.getValue();
            if (!frag.isStructured() || frag.meta() == null) continue;

            byte[] minB = frag.meta().minValue();
            byte[] maxB = frag.meta().maxValue();
            if (minB == null || maxB == null) continue;

            if (matchOp(req.op(), minB, maxB, req.value1(), req.value2())) {
                // Extract fragId from key
                String key = entry.getKey();
                long fragId = Long.parseLong(key.substring(key.lastIndexOf('/') + 1));
                candidates.add(fragId);
            }
        }

        // Intersect with remaining columns
        for (int ci = 1; ci < req.columns().size(); ci++) {
            String colPrefix = snap + "/" + req.namespace() + "/" + req.table() + "/" + req.columns().get(ci) + "/";
            Set<Long> colCandidates = new HashSet<>();
            for (Map.Entry<String, Fragment> entry : fragments.entrySet()) {
                if (!entry.getKey().startsWith(colPrefix)) continue;
                Fragment frag = entry.getValue();
                if (!frag.isStructured() || frag.meta() == null) continue;
                byte[] minB = frag.meta().minValue();
                byte[] maxB = frag.meta().maxValue();
                if (minB == null || maxB == null) continue;
                if (matchOp(req.op(), minB, maxB, req.value1(), req.value2())) {
                    String key = entry.getKey();
                    long fragId = Long.parseLong(key.substring(key.lastIndexOf('/') + 1));
                    colCandidates.add(fragId);
                }
            }
            candidates.retainAll(colCandidates);
        }

        List<Long> result = new ArrayList<>(candidates);
        Collections.sort(result);
        return result;
    }

    private static boolean matchOp(FragmentSearchOp op, byte[] fMin, byte[] fMax, byte[] v1, byte[] v2) {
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

    // ── searchRows ────────────────────────────────────────────────────────────

    @Override
    public SearchResult searchRows(FragmentSearchRequest req) throws MdbException {
        List<Long> fragmentIds = searchFragments(req);
        String searchCol = req.columns().isEmpty() ? null : req.columns().get(0);

        TableDescriptor td = schemas.get(tableKey(req.snapshot(), req.namespace(), req.table()));
        ColumnDescriptor searchDesc = (searchCol != null && td != null) ? td.column(searchCol) : null;

        List<RowResult> rows = new ArrayList<>();

        for (long fragId : fragmentIds) {
            FragmentId fid = new FragmentId(req.snapshot(), req.namespace(), req.table(),
                searchCol != null ? searchCol : "", fragId);
            Fragment frag = load(fid);
            if (frag == null || !frag.isStructured()) continue;
            byte[] data = frag.data();

            List<Integer> matchingRows;
            if (searchDesc != null && searchDesc.indexed()
                    && searchDesc.type() != ColumnType.TEXT
                    && searchDesc.type() != ColumnType.BYTE_ARRAY) {
                matchingRows = ColumnValueCodec.searchFixedIndexed(data, searchDesc,
                    req.value1(), req.value2(), req.op());
            } else {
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
                            ColumnDescriptor colDesc = (td != null) ? td.column(colName) : null;
                            byte[] enc = extractRowValue(colFrag.data(), colDesc, rowIdx);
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
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY;
        if (variable) return result;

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
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY;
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
            case IN_RANGE       -> Arrays.compareUnsigned(enc, v1) >= 0 && Arrays.compareUnsigned(enc, v2) <= 0;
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
        InMemPkIndex idx = pkIndexes.get(tableKey(snapshot, namespace, table));
        if (idx == null) return null;
        List<String> hexKeys = keyValues.stream().map(InMemoryFragmentStore::toHex).toList();
        return idx.lookup(hexKeys)
                  .map(e -> new RowLocation(e.fragmentId(), e.rowIndex()))
                  .orElse(null);
    }

    // ── materializeSnapshot ───────────────────────────────────────────────────

    @Override
    public void materializeSnapshot(String sourceSnapshot, String targetSnapshot) throws MdbException {
        Map<String, Fragment> effective = collectEffectiveFragments(sourceSnapshot, new HashSet<>(), new HashSet<>());
        String targetSnap = snap(targetSnapshot);
        String sourceSnap = snap(sourceSnapshot);

        for (Map.Entry<String, Fragment> entry : effective.entrySet()) {
            // Replace the source snapshot prefix with the target snapshot prefix in the key
            String oldKey = entry.getKey();
            String newKey = targetSnap + oldKey.substring(sourceSnap.length());
            FragmentId oldId = entry.getValue().id();
            FragmentId newId = new FragmentId(targetSnapshot, oldId.namespace(), oldId.table(),
                oldId.column(), oldId.fragmentId());
            fragments.put(newKey, entry.getValue().isStructured()
                ? Fragment.structured(newId, entry.getValue().data(), entry.getValue().meta())
                : Fragment.uncompressed(newId, entry.getValue().data()));
        }

        // Copy schemas from source chain
        copySchemaChain(sourceSnapshot, targetSnapshot, new HashSet<>());
    }

    private Map<String, Fragment> collectEffectiveFragments(String snapshot, Set<String> visited,
                                                              Set<String> deletedKeys) {
        String snap = snap(snapshot);
        if (!visited.add(snap)) return Map.of();

        Map<String, Fragment> result = new LinkedHashMap<>();
        String prefix = snap + "/";

        InMemDeltaMeta delta = deltaChain.get(snap);
        if (delta != null) {
            // Add deletions from this layer
            deletedKeys.addAll(delta.deletions());
            // Collect direct fragments from this layer
            for (Map.Entry<String, Fragment> e : fragments.entrySet()) {
                if (e.getKey().startsWith(prefix)) result.put(e.getKey(), e.getValue());
            }
            // Merge base
            Map<String, Fragment> base = collectEffectiveFragments(delta.baseSnapshot(), visited, deletedKeys);
            for (Map.Entry<String, Fragment> e : base.entrySet()) {
                if (!result.containsKey(e.getKey())) result.put(e.getKey(), e.getValue());
            }
        } else {
            for (Map.Entry<String, Fragment> e : fragments.entrySet()) {
                if (e.getKey().startsWith(prefix)) result.put(e.getKey(), e.getValue());
            }
        }

        // Remove deleted keys
        result.keySet().removeIf(k -> {
            // Extract ns/table/col/fragId part from key (after snap prefix)
            String relPart = k.substring(snap.length() + 1);
            return deletedKeys.contains(relPart);
        });

        return result;
    }

    private void copySchemaChain(String source, String target, Set<String> visited) {
        String snap = snap(source);
        if (!visited.add(snap)) return;

        // Copy all schema entries from source
        String prefix = snap + "/";
        for (Map.Entry<String, TableDescriptor> e : schemas.entrySet()) {
            if (e.getKey().startsWith(prefix)) {
                String newKey = snap(target) + e.getKey().substring(snap.length());
                schemas.putIfAbsent(newKey, e.getValue());
            }
        }

        InMemDeltaMeta delta = deltaChain.get(snap);
        if (delta != null) copySchemaChain(delta.baseSnapshot(), target, visited);
    }

    // ── vacuum ────────────────────────────────────────────────────────────────

    @Override
    public VacuumResult vacuum(VacuumRequest req) throws MdbException {
        long startMs = System.currentTimeMillis();
        String snap = snap(req.snapshot());
        String ns = req.namespace() != null ? req.namespace() : "";

        List<String> targetTables = resolveVacuumTables(req, snap);
        Set<String> referringTables = findReferringTables(snap, req.namespace(), targetTables);

        Set<String> allTables = new LinkedHashSet<>(targetTables);
        allTables.addAll(referringTables);
        lockManager.lockWriteAll(snap, ns, allTables);
        try {
            return doVacuum(snap, req.namespace(), targetTables, referringTables, startMs);
        } finally {
            lockManager.unlockWriteAll(snap, ns, allTables);
        }
    }

    private List<String> resolveVacuumTables(VacuumRequest req, String snap) {
        return switch (req.scope()) {
            case TABLE, TABLES -> req.tables() != null ? req.tables() : List.of();
            case NAMESPACE -> listTablesInNamespace(snap, req.namespace());
            case DB -> listAllTables(snap);
        };
    }

    private List<String> listTablesInNamespace(String snap, String namespace) {
        if (namespace == null) return List.of();
        String prefix = snap + "/" + namespace + "/";
        Set<String> tables = new LinkedHashSet<>();
        collectTablesFromPrefix(prefix, snap.length() + 1 + namespace.length() + 1, tables);
        return new ArrayList<>(tables);
    }

    private List<String> listAllTables(String snap) {
        String prefix = snap + "/";
        Set<String> tables = new LinkedHashSet<>();
        for (String key : fragments.keySet()) {
            if (key.startsWith(prefix)) {
                String rest = key.substring(prefix.length()); // ns/table/col/fragId
                String[] parts = rest.split("/", 3);
                if (parts.length >= 2) tables.add(parts[1]);
            }
        }
        return new ArrayList<>(tables);
    }

    private void collectTablesFromPrefix(String prefix, int nsEnd, Set<String> tables) {
        for (String key : fragments.keySet()) {
            if (key.startsWith(prefix)) {
                String rest = key.substring(prefix.length()); // table/col/fragId
                int slash = rest.indexOf('/');
                if (slash > 0) tables.add(rest.substring(0, slash));
            }
        }
    }

    private Set<String> findReferringTables(String snap, String namespace, List<String> targetTables) {
        Set<String> result = new HashSet<>();
        if (namespace == null) return result;
        Set<String> targetSet = new HashSet<>(targetTables);
        String prefix = snap + "/" + namespace + "/";
        Set<String> allTables = new LinkedHashSet<>(listTablesInNamespace(snap, namespace));

        for (String table : allTables) {
            if (targetSet.contains(table)) continue;
            TableDescriptor td = schemas.get(snap + "/" + namespace + "/" + table);
            if (td == null) continue;
            for (ColumnDescriptor col : td.columns()) {
                if (col.type() == ColumnType.REFERENCE
                        && namespace.equals(col.referencedNamespace())
                        && targetSet.contains(col.referencedTable())) {
                    result.add(table);
                    break;
                }
            }
        }
        return result;
    }

    private VacuumResult doVacuum(String snap, String namespace,
                                   List<String> targetTables, Set<String> referringTables,
                                   long startMs) {
        long fragsBefore = 0, fragsAfter = 0, refsUpdated = 0;
        Map<String, Map<Long, Long>> remapByTable = new LinkedHashMap<>();

        for (String table : targetTables) {
            String ns = namespace != null ? namespace : inferNamespace(snap, table);
            if (ns == null) continue;

            // Collect all fragment IDs for this table in any column
            String tablePrefix = snap + "/" + ns + "/" + table + "/";
            Map<String, Set<Long>> fragsByCol = new LinkedHashMap<>();
            for (String key : fragments.keySet()) {
                if (!key.startsWith(tablePrefix)) continue;
                String rest = key.substring(tablePrefix.length()); // col/fragId
                int slash = rest.indexOf('/');
                if (slash < 0) continue;
                String col = rest.substring(0, slash);
                long fragId = Long.parseLong(rest.substring(slash + 1));
                fragsByCol.computeIfAbsent(col, k -> new LinkedHashSet<>()).add(fragId);
                fragsBefore++;
            }

            // Compute all unique fragment IDs across columns
            Set<Long> allFragIds = new LinkedHashSet<>();
            for (Set<Long> ids : fragsByCol.values()) allFragIds.addAll(ids);
            List<Long> sorted = new ArrayList<>(allFragIds);
            Collections.sort(sorted);
            fragsAfter += sorted.size();

            // Build remap
            Map<Long, Long> remap = new LinkedHashMap<>();
            long newId = 1;
            for (long oldId : sorted) {
                if (oldId != newId) remap.put(oldId, newId);
                newId++;
            }

            remapByTable.put(table, remap);
            if (remap.isEmpty()) continue;

            // Apply remap: remove old keys, insert with new fragment IDs
            for (Map.Entry<String, Set<Long>> colEntry : fragsByCol.entrySet()) {
                String col = colEntry.getKey();
                for (long oldFragId : colEntry.getValue()) {
                    long newFragId = remap.getOrDefault(oldFragId, oldFragId);
                    if (oldFragId == newFragId) continue;

                    String oldKey = snap + "/" + ns + "/" + table + "/" + col + "/" + oldFragId;
                    Fragment frag = fragments.remove(oldKey);
                    if (frag == null) continue;
                    FragmentId newFid = new FragmentId(frag.id().snapshot(), ns, table, col, newFragId);
                    Fragment newFrag = frag.isStructured()
                        ? Fragment.structured(newFid, frag.data(), frag.meta())
                        : Fragment.uncompressed(newFid, frag.data());
                    fragments.put(snap + "/" + ns + "/" + table + "/" + col + "/" + newFragId, newFrag);
                }
            }

            // Update PK index
            String pkKey = snap + "/" + ns + "/" + table;
            InMemPkIndex idx = pkIndexes.get(pkKey);
            if (idx != null) idx.remapFragmentIds(remap);
        }

        // Fix references in referring tables
        for (String refTable : referringTables) {
            String ns = namespace != null ? namespace : inferNamespace(snap, refTable);
            if (ns == null) continue;
            TableDescriptor td = schemas.get(snap + "/" + ns + "/" + refTable);
            if (td == null) continue;

            for (ColumnDescriptor col : td.columns()) {
                if (col.type() != ColumnType.REFERENCE) continue;
                String targetTable = col.referencedTable();
                Map<Long, Long> remap = remapByTable.get(targetTable);
                if (remap == null || remap.isEmpty()) continue;

                String colPrefix = snap + "/" + ns + "/" + refTable + "/" + col.name() + "/";
                List<Map.Entry<String, Fragment>> toFix = fragments.entrySet().stream()
                    .filter(e -> e.getKey().startsWith(colPrefix))
                    .collect(Collectors.toList());

                for (Map.Entry<String, Fragment> e : toFix) {
                    Fragment frag = e.getValue();
                    if (!frag.isStructured()) continue;
                    long updated = fixupReferenceFragment(frag, col, remap);
                    refsUpdated += updated;
                }
            }
        }

        long durationMs = System.currentTimeMillis() - startMs;
        return new VacuumResult(targetTables.size(), fragsBefore, fragsAfter,
            0, 0, refsUpdated, 0, durationMs);
    }

    private String inferNamespace(String snap, String table) {
        String prefix = snap + "/";
        for (String key : fragments.keySet()) {
            if (!key.startsWith(prefix)) continue;
            String rest = key.substring(prefix.length());
            String[] parts = rest.split("/", 3);
            if (parts.length >= 2 && parts[1].equals(table)) return parts[0];
        }
        return null;
    }

    private long fixupReferenceFragment(Fragment frag, ColumnDescriptor col, Map<Long, Long> remap) {
        byte[] data = frag.data();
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
            if (flag == 0 || flag == 1) continue;

            long encRef = 0;
            for (int b = 0; b < 8; b++) encRef = (encRef << 8) | (newData[off + valOff + b] & 0xFF);
            long ref = encRef ^ Long.MIN_VALUE;
            long oldFragId = ref >>> col.rowBits();
            long rowIdx = ref & col.maxRowIndex();
            Long newFragId = remap.get(oldFragId);
            if (newFragId != null) {
                long newRef = (newFragId << col.rowBits()) | rowIdx;
                long newEncRef = newRef ^ Long.MIN_VALUE;
                for (int b = 0; b < 8; b++) newData[off + valOff + b] = (byte)(newEncRef >>> (56 - b * 8));
                changed = true;
                updated++;
            }
        }

        if (changed) {
            FragmentId id = frag.id();
            Fragment updated2 = Fragment.structured(id, newData, frag.meta());
            fragments.put(fragKey(id), updated2);
        }
        return updated;
    }

    // ── drop ─────────────────────────────────────────────────────────────────

    @Override
    public void drop(DropRequest req) throws MdbException {
        String snap = snap(req.snapshot());
        String ns = req.namespace();
        String tbl = req.table();

        // Find all tables with REFERENCE columns pointing to this table
        Map<String, List<ColumnDescriptor>> incomingRefs = findIncomingReferences(snap, ns, tbl);

        if (!incomingRefs.isEmpty()) {
            boolean allCascade = incomingRefs.values().stream()
                .flatMap(Collection::stream)
                .allMatch(ColumnDescriptor::cascadeDelete);

            if (!allCascade) {
                Map<String, List<String>> refColNames = new LinkedHashMap<>();
                for (var entry : incomingRefs.entrySet()) {
                    refColNames.put(entry.getKey(), entry.getValue().stream()
                        .map(ColumnDescriptor::name).toList());
                }
                throw new ReferentialIntegrityException(tbl, refColNames);
            }

            // Cascade: delete all reference column fragments in referring tables
            for (var entry : incomingRefs.entrySet()) {
                cascadeDeleteFragments(snap, ns, entry.getKey(), entry.getValue());
            }
        }

        lockManager.lockWrite(snap, ns, tbl);
        try {
            // Delete all fragments for this table
            String tablePrefix = snap + "/" + ns + "/" + tbl + "/";
            fragments.keySet().removeIf(k -> k.startsWith(tablePrefix));
            pkIndexes.remove(snap + "/" + ns + "/" + tbl);
            if (req.dropSchema()) {
                schemas.remove(snap + "/" + ns + "/" + tbl);
            }
        } finally {
            lockManager.unlockWrite(snap, ns, tbl);
        }
    }

    private Map<String, List<ColumnDescriptor>> findIncomingReferences(String snap, String ns, String tbl) {
        Map<String, List<ColumnDescriptor>> result = new LinkedHashMap<>();
        List<String> allTables = listTablesInNamespace(snap, ns);
        for (String table : allTables) {
            if (table.equals(tbl)) continue;
            TableDescriptor td = schemas.get(snap + "/" + ns + "/" + table);
            if (td == null) continue;
            List<ColumnDescriptor> refs = td.columns().stream()
                .filter(c -> c.type() == ColumnType.REFERENCE
                    && ns.equals(c.referencedNamespace())
                    && tbl.equals(c.referencedTable()))
                .toList();
            if (!refs.isEmpty()) result.put(table, refs);
        }
        return result;
    }

    private void cascadeDeleteFragments(String snap, String ns, String refTable,
                                         List<ColumnDescriptor> refCols) {
        for (ColumnDescriptor col : refCols) {
            String colPrefix = snap + "/" + ns + "/" + refTable + "/" + col.name() + "/";
            fragments.keySet().removeIf(k -> k.startsWith(colPrefix));
        }
    }

    // ── delta commit ──────────────────────────────────────────────────────────

    /**
     * Create an in-memory delta snapshot from a tx snapshot pointing to a base snapshot.
     *
     * @param txSnapshot     snapshot containing changed fragments
     * @param targetSnapshot base snapshot for the delta
     * @return name of the new delta snapshot
     */
    public String commitDelta(String txSnapshot, String targetSnapshot) {
        String uuid8 = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String deltaName = "_delta_" + uuid8 + "_of_" + targetSnapshot;
        String txSnap = snap(txSnapshot);
        String deltaSnap = snap(deltaName);

        // Copy all fragments from tx snapshot to delta snapshot
        String txPrefix = txSnap + "/";
        for (Map.Entry<String, Fragment> e : fragments.entrySet()) {
            if (!e.getKey().startsWith(txPrefix)) continue;
            String rest = e.getKey().substring(txPrefix.length());
            String newKey = deltaSnap + "/" + rest;
            Fragment old = e.getValue();
            // Rebuild fragment with new snapshot name
            String[] parts = rest.split("/", 4);
            if (parts.length < 4) continue;
            FragmentId newId = new FragmentId(deltaName, parts[0], parts[1], parts[2],
                Long.parseLong(parts[3]));
            Fragment newFrag = old.isStructured()
                ? Fragment.structured(newId, old.data(), old.meta())
                : Fragment.uncompressed(newId, old.data());
            fragments.put(newKey, newFrag);
        }

        // Register delta chain
        deltaChain.put(deltaSnap, new InMemDeltaMeta(targetSnapshot, Set.of()));
        return deltaName;
    }

    // ── schema operations (TableDescriptorStore equivalent) ───────────────────

    /** Save a table descriptor into the in-memory schema map. */
    public void saveTableDescriptor(String snapshot, TableDescriptor desc) {
        schemas.put(tableKey(snapshot, desc.namespace(), desc.table()), desc);
    }

    /** Load a table descriptor (delta-chain aware). */
    public TableDescriptor loadTableDescriptor(String snapshot, String ns, String table) {
        TableDescriptor td = schemas.get(tableKey(snapshot, ns, table));
        if (td != null) return td;
        // Walk delta chain
        String snap = snap(snapshot);
        Set<String> visited = new HashSet<>();
        while (td == null) {
            if (!visited.add(snap)) break;
            InMemDeltaMeta delta = deltaChain.get(snap);
            if (delta == null) break;
            snap = snap(delta.baseSnapshot());
            td = schemas.get(snap + "/" + ns + "/" + table);
        }
        return td;
    }

    /**
     * Expose a {@link TableDescriptorStore} view backed by this in-memory store.
     * Used by benchmarks and tests that expect a {@code TableDescriptorStore}.
     */
    public TableDescriptorStore tableDescriptorStore() {
        return new TableDescriptorStore() {
            @Override
            public TableDescriptor load(String snapshot, String namespace, String table) {
                return loadTableDescriptor(snapshot, namespace, table);
            }

            @Override
            public void save(String snapshot, TableDescriptor descriptor) {
                saveTableDescriptor(snapshot, descriptor);
            }
        };
    }

    // ── close ─────────────────────────────────────────────────────────────────

    @Override
    public void close() {
        fragments.clear();
        schemas.clear();
        pkIndexes.clear();
        deltaChain.clear();
    }
}
