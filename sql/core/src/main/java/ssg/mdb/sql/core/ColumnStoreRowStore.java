package ssg.mdb.sql.core;

import ssg.mdb.api.*;
import ssg.mdb.sql.api.RowScanResult;
import ssg.mdb.sql.api.RowStore;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Row-oriented store built on top of a column-store {@link FragmentStore}.
 *
 * <p>Fragment layout (per column): {@code [rowCount(4 BE)][entry0]...[entryN-1]}
 * where each entry is {@code [valueLen(4 BE)][value bytes]} (valueLen=0 means null).
 *
 * <p>Row IDs encode {@code (fragmentId, rowIndex)} as {@code (fragmentId << rowBits) | rowIndex}
 * where {@code rowBits} defaults to 32.
 */
public class ColumnStoreRowStore implements RowStore {

    private static final int DEFAULT_ROW_BITS = 32;
    private static final int ROWS_PER_FRAGMENT = 65535;

    private final FragmentStore store;
    private final TableDescriptorStore descriptorStore;

    /** Per-(snap,ns,table) next row slot tracker. Key = "snap\0ns\0table". */
    private final ConcurrentHashMap<String, AtomicLong> nextRowSlot = new ConcurrentHashMap<>();

    public ColumnStoreRowStore(FragmentStore store, TableDescriptorStore descriptorStore) {
        this.store = store;
        this.descriptorStore = descriptorStore;
    }

    // ── Row ID helpers ────────────────────────────────────────────────────────

    private int rowBitsFor(String snap, String ns, String table) throws MdbException {
        TableDescriptor td = descriptorStore.load(snap, ns, table);
        if (td == null) return DEFAULT_ROW_BITS;
        return td.columns().stream()
            .filter(ColumnDescriptor::unique)
            .findFirst()
            .map(ColumnDescriptor::rowBits)
            .orElse(DEFAULT_ROW_BITS);
    }

    private long rowMask(int rowBits)                    { return (1L << rowBits) - 1; }
    private long encodeRowId(long fragId, long rowIndex, int rowBits) { return (fragId << rowBits) | rowIndex; }
    private long decodeFragmentId(long rowId, int rowBits) { return rowId >>> rowBits; }
    private long decodeRowIndex(long rowId, int rowBits)   { return rowId & rowMask(rowBits); }

    private String slotKey(String snap, String ns, String table) {
        return snap + "\0" + ns + "\0" + table;
    }

    // ── insertRow ─────────────────────────────────────────────────────────────

    @Override
    public long insertRow(String snapshot, String ns, String table, Object[] values) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, ns, table);
        if (td == null) throw new MdbException("No schema for " + ns + "." + table);
        List<ColumnDescriptor> cols = td.columns();

        int rowBits = rowBitsFor(snapshot, ns, table);
        String key = slotKey(snapshot, ns, table);
        AtomicLong slot = nextRowSlot.computeIfAbsent(key, k -> {
            // Try to find the current high-water mark from existing fragments
            long nextSlot = 0;
            for (ColumnDescriptor col : cols) {
                for (long fid = 0; fid < Long.MAX_VALUE; fid++) {
                    try {
                        FragmentId fKey = new FragmentId(snapshot, ns, table, col.name(), fid);
                        if (!store.exists(fKey)) break;
                        Fragment f = store.load(fKey);
                        if (f != null) {
                            int count = readRowCount(f.data());
                            nextSlot = Math.max(nextSlot, fid * ROWS_PER_FRAGMENT + count);
                        }
                    } catch (MdbException e) {
                        break;
                    }
                }
                break; // only need one column to find row count
            }
            return new AtomicLong(nextSlot);
        });

        long rowSlot = slot.getAndIncrement();
        long fragId = rowSlot / ROWS_PER_FRAGMENT;
        long rowIndex = rowSlot % ROWS_PER_FRAGMENT;

        // Write value into each column's fragment
        for (int i = 0; i < cols.size(); i++) {
            ColumnDescriptor col = cols.get(i);
            Object value = (i < values.length) ? values[i] : null;
            FragmentId fid = new FragmentId(snapshot, ns, table, col.name(), fragId);

            // Load existing fragment data or create empty
            byte[] existing = new byte[0];
            try {
                if (store.exists(fid)) {
                    Fragment f = store.load(fid);
                    existing = f.data();
                }
            } catch (MdbException ignored) {}

            byte[] updated = appendRow(existing, col, value, (int) rowIndex);
            store.save(Fragment.uncompressed(fid, updated));
        }

        return encodeRowId(fragId, rowIndex, rowBits);
    }

    // ── readRow ───────────────────────────────────────────────────────────────

    @Override
    public Object[] readRow(String snapshot, String ns, String table, long rowId) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, ns, table);
        if (td == null) return null;
        List<ColumnDescriptor> cols = td.columns();
        int rowBits = rowBitsFor(snapshot, ns, table);
        long fragId = decodeFragmentId(rowId, rowBits);
        int rowIndex = (int) decodeRowIndex(rowId, rowBits);

        Object[] row = new Object[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            ColumnDescriptor col = cols.get(i);
            FragmentId fid = new FragmentId(snapshot, ns, table, col.name(), fragId);
            try {
                if (!store.exists(fid)) { row[i] = null; continue; }
                Fragment f = store.load(fid);
                row[i] = readRowAt(f.data(), col, rowIndex);
            } catch (MdbException e) {
                row[i] = null;
            }
        }
        return row;
    }

    // ── updateRow ─────────────────────────────────────────────────────────────

    @Override
    public void updateRow(String snapshot, String ns, String table, long rowId, Object[] values) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, ns, table);
        if (td == null) throw new MdbException("No schema for " + ns + "." + table);
        List<ColumnDescriptor> cols = td.columns();
        int rowBits = rowBitsFor(snapshot, ns, table);
        long fragId = decodeFragmentId(rowId, rowBits);
        int rowIndex = (int) decodeRowIndex(rowId, rowBits);

        for (int i = 0; i < cols.size(); i++) {
            ColumnDescriptor col = cols.get(i);
            Object value = (i < values.length) ? values[i] : null;
            FragmentId fid = new FragmentId(snapshot, ns, table, col.name(), fragId);

            byte[] existing = new byte[0];
            try {
                if (store.exists(fid)) existing = store.load(fid).data();
            } catch (MdbException ignored) {}

            byte[] updated = setRowAt(existing, col, rowIndex, value);
            store.save(Fragment.uncompressed(fid, updated));
        }
    }

    // ── deleteRow ─────────────────────────────────────────────────────────────

    @Override
    public void deleteRow(String snapshot, String ns, String table, long rowId) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, ns, table);
        if (td == null) return;
        List<ColumnDescriptor> cols = td.columns();
        int rowBits = rowBitsFor(snapshot, ns, table);
        long fragId = decodeFragmentId(rowId, rowBits);
        int rowIndex = (int) decodeRowIndex(rowId, rowBits);

        for (ColumnDescriptor col : cols) {
            FragmentId fid = new FragmentId(snapshot, ns, table, col.name(), fragId);
            try {
                if (!store.exists(fid)) continue;
                byte[] existing = store.load(fid).data();
                byte[] updated = markDeletedAt(existing, rowIndex);
                store.save(Fragment.uncompressed(fid, updated));
            } catch (MdbException ignored) {}
        }
    }

    // ── scanRows ──────────────────────────────────────────────────────────────

    @Override
    public RowScanResult scanRows(String snapshot, String ns, String table) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, ns, table);
        if (td == null) return new RowScanResult(new long[0], List.of());
        List<ColumnDescriptor> cols = td.columns();
        int rowBits = rowBitsFor(snapshot, ns, table);

        // Find all fragment IDs for the first column
        List<Long> fragIds = new ArrayList<>();
        if (!cols.isEmpty()) {
            for (long fid = 0; fid < Long.MAX_VALUE; fid++) {
                FragmentId key = new FragmentId(snapshot, ns, table, cols.get(0).name(), fid);
                if (!store.exists(key)) break;
                fragIds.add(fid);
            }
        }

        List<long[]> rowIdBuffer = new ArrayList<>();
        List<Object[]> rowBuffer = new ArrayList<>();

        for (long fragId : fragIds) {
            // Read row count from first column
            FragmentId firstFid = new FragmentId(snapshot, ns, table, cols.get(0).name(), fragId);
            Fragment firstFrag = store.load(firstFid);
            if (firstFrag == null) continue;
            int rowCount = readRowCount(firstFrag.data());

            // Load all column fragments for this fragId
            Map<String, byte[]> colData = new HashMap<>();
            colData.put(cols.get(0).name(), firstFrag.data());
            for (int c = 1; c < cols.size(); c++) {
                FragmentId fid = new FragmentId(snapshot, ns, table, cols.get(c).name(), fragId);
                try {
                    if (store.exists(fid)) colData.put(cols.get(c).name(), store.load(fid).data());
                } catch (MdbException ignored) {}
            }

            for (int rowIdx = 0; rowIdx < rowCount; rowIdx++) {
                // Check if deleted (use first column's flags)
                if (isDeletedAt(firstFrag.data(), rowIdx)) continue;

                Object[] row = new Object[cols.size()];
                for (int c = 0; c < cols.size(); c++) {
                    byte[] data = colData.get(cols.get(c).name());
                    row[c] = (data != null) ? readRowAt(data, cols.get(c), rowIdx) : null;
                }
                rowBuffer.add(row);
                rowIdBuffer.add(new long[]{encodeRowId(fragId, rowIdx, rowBits)});
            }
        }

        long[] rowIds = new long[rowIdBuffer.size()];
        for (int i = 0; i < rowIds.length; i++) rowIds[i] = rowIdBuffer.get(i)[0];
        return new RowScanResult(rowIds, rowBuffer);
    }

    // ── findRows ──────────────────────────────────────────────────────────────

    @Override
    public RowScanResult findRows(FragmentSearchRequest req) throws MdbException {
        SearchResult sr = store.searchRows(req);
        TableDescriptor td = descriptorStore.load(req.snapshot(), req.namespace(), req.table());
        if (td == null) return new RowScanResult(new long[0], List.of());
        List<ColumnDescriptor> cols = td.columns();
        int rowBits = rowBitsFor(req.snapshot(), req.namespace(), req.table());

        List<long[]> rowIds = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();

        for (RowResult rr : sr.rows()) {
            long rowId = encodeRowId(rr.fragmentId(), rr.rowIndex(), rowBits);
            Object[] row = new Object[cols.size()];
            for (int i = 0; i < cols.size(); i++) {
                ColumnDescriptor col = cols.get(i);
                byte[] enc = rr.columnValues().get(col.name());
                if (enc != null && enc.length > 0) {
                    row[i] = ColumnValueEncoder.decodeFrom(
                        new ByteSlice(enc), col.type(), enc.length);
                }
            }
            rows.add(row);
            rowIds.add(new long[]{rowId});
        }

        long[] ids = new long[rowIds.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = rowIds.get(i)[0];
        return new RowScanResult(ids, rows);
    }

    // ── Fragment binary format helpers ────────────────────────────────────────

    /**
     * Fragment format:
     * [rowCount(4 BE)] [deleted_bits: ceil(rowCount/8) bytes]
     *   [entry0_len(4 BE)] [entry0 value bytes]
     *   ...
     *
     * deleted_bits: bit i of byte (i/8) is set if row i is deleted.
     * Entry len=0 means null.
     *
     * For random-access we store a fixed-size header then variable entries.
     * To keep it simple we rebuild the whole fragment on write.
     */

    private static final int HEADER_SIZE = 4; // rowCount only; deleted bits follow separately

    /** Read row count from fragment data. */
    private int readRowCount(byte[] data) {
        if (data == null || data.length < 4) return 0;
        return ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
    }

    /** Read all entries from a fragment as list of (valueLen, valueBytes) pairs. */
    private List<byte[]> readAllEntries(byte[] data) {
        if (data == null || data.length < 4) return new ArrayList<>();
        int rowCount = readRowCount(data);
        int deletedBytes = (rowCount + 7) / 8;
        int pos = 4 + deletedBytes;
        List<byte[]> entries = new ArrayList<>(rowCount);
        for (int i = 0; i < rowCount; i++) {
            if (pos + 4 > data.length) { entries.add(null); continue; }
            int len = ((data[pos] & 0xFF) << 24) | ((data[pos+1] & 0xFF) << 16) | ((data[pos+2] & 0xFF) << 8) | (data[pos+3] & 0xFF);
            pos += 4;
            if (len == 0) { entries.add(new byte[0]); continue; }
            if (pos + len > data.length) { entries.add(new byte[0]); continue; }
            byte[] v = new byte[len];
            System.arraycopy(data, pos, v, 0, len);
            pos += len;
            entries.add(v);
        }
        return entries;
    }

    /** Read deleted bits from fragment data. */
    private byte[] readDeletedBits(byte[] data) {
        if (data == null || data.length < 4) return new byte[0];
        int rowCount = readRowCount(data);
        int deletedBytes = (rowCount + 7) / 8;
        if (data.length < 4 + deletedBytes) return new byte[deletedBytes];
        byte[] bits = new byte[deletedBytes];
        System.arraycopy(data, 4, bits, 0, deletedBytes);
        return bits;
    }

    private boolean isDeletedAt(byte[] data, int rowIndex) {
        byte[] bits = readDeletedBits(data);
        int byteIdx = rowIndex / 8;
        if (byteIdx >= bits.length) return false;
        return (bits[byteIdx] & (1 << (rowIndex % 8))) != 0;
    }

    /** Encode all entries back to fragment bytes. */
    private byte[] encodeFragment(int rowCount, byte[] deletedBits, List<byte[]> entries) {
        int totalValueBytes = entries.stream().mapToInt(e -> e == null ? 0 : e.length).sum();
        int totalSize = 4 + deletedBits.length + entries.size() * 4 + totalValueBytes;
        byte[] out = new byte[totalSize];
        out[0] = (byte)(rowCount >> 24); out[1] = (byte)(rowCount >> 16);
        out[2] = (byte)(rowCount >> 8);  out[3] = (byte)rowCount;
        System.arraycopy(deletedBits, 0, out, 4, deletedBits.length);
        int pos = 4 + deletedBits.length;
        for (byte[] e : entries) {
            int len = (e == null) ? 0 : e.length;
            out[pos] = (byte)(len >> 24); out[pos+1] = (byte)(len >> 16);
            out[pos+2] = (byte)(len >> 8); out[pos+3] = (byte)len;
            pos += 4;
            if (len > 0) { System.arraycopy(e, 0, out, pos, len); pos += len; }
        }
        return out;
    }

    /**
     * Append a row at the given rowIndex (must equal current rowCount).
     * If rowIndex > current rowCount, pad with nulls.
     */
    private byte[] appendRow(byte[] existing, ColumnDescriptor col, Object value, int rowIndex) {
        List<byte[]> entries = new ArrayList<>(readAllEntries(existing));
        byte[] deletedBits = readDeletedBits(existing);

        // Pad if needed
        while (entries.size() < rowIndex) entries.add(new byte[0]);

        byte[] encoded = encodeValue(col, value);
        if (entries.size() == rowIndex) {
            entries.add(encoded);
        } else {
            entries.set(rowIndex, encoded);
        }

        int rowCount = entries.size();
        int newDelBytes = (rowCount + 7) / 8;
        byte[] newDelBits = new byte[newDelBytes];
        System.arraycopy(deletedBits, 0, newDelBits, 0, Math.min(deletedBits.length, newDelBytes));
        return encodeFragment(rowCount, newDelBits, entries);
    }

    /** Set (update) a specific row in the fragment. */
    private byte[] setRowAt(byte[] existing, ColumnDescriptor col, int rowIndex, Object value) {
        List<byte[]> entries = new ArrayList<>(readAllEntries(existing));
        byte[] deletedBits = readDeletedBits(existing);
        // Pad if needed
        while (entries.size() <= rowIndex) entries.add(new byte[0]);
        entries.set(rowIndex, encodeValue(col, value));
        int rowCount = entries.size();
        int newDelBytes = (rowCount + 7) / 8;
        byte[] newDelBits = new byte[newDelBytes];
        System.arraycopy(deletedBits, 0, newDelBits, 0, Math.min(deletedBits.length, newDelBytes));
        return encodeFragment(rowCount, newDelBits, entries);
    }

    /** Mark a row as deleted. */
    private byte[] markDeletedAt(byte[] existing, int rowIndex) {
        int rowCount = readRowCount(existing);
        List<byte[]> entries = readAllEntries(existing);
        int delBytes = (rowCount + 7) / 8;
        byte[] deletedBits = new byte[delBytes];
        byte[] existingBits = readDeletedBits(existing);
        System.arraycopy(existingBits, 0, deletedBits, 0, Math.min(existingBits.length, deletedBits.length));
        if (rowIndex >= 0 && rowIndex / 8 < delBytes) {
            deletedBits[rowIndex / 8] |= (byte)(1 << (rowIndex % 8));
        }
        return encodeFragment(rowCount, deletedBits, entries);
    }

    /** Read a specific row value from fragment data. */
    private Object readRowAt(byte[] data, ColumnDescriptor col, int rowIndex) {
        List<byte[]> entries = readAllEntries(data);
        if (rowIndex >= entries.size()) return null;
        byte[] enc = entries.get(rowIndex);
        if (enc == null || enc.length == 0) return null;
        return ColumnValueEncoder.decodeFrom(new ByteSlice(enc), col.type(), enc.length);
    }

    /** Encode a single value for storage. */
    private byte[] encodeValue(ColumnDescriptor col, Object value) {
        if (value == null) return new byte[0];
        int size = ColumnValueEncoder.encodedSize(col.type(), value);
        byte[] buf = new byte[size];
        ColumnValueEncoder.encodeInto(new ByteSlice(buf), col.type(), value);
        return buf;
    }
}
