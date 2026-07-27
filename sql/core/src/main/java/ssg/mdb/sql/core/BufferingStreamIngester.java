package ssg.mdb.sql.core;

import ssg.mdb.api.*;
import ssg.mdb.sql.api.StreamIngester;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Buffering {@link StreamIngester} that accumulates rows in memory and flushes them to
 * column fragments when the buffer reaches {@code rowsPerFragment}.
 *
 * <p>The implicit first column written per row is {@code _ts} (LONG) holding the ingest timestamp.
 * The descriptor must include a {@code _ts} column as the first column for schema-aware encoding.
 * If no descriptor is found, raw bytes are stored with the timestamp prepended.
 *
 * <p>Thread-safe: each table's buffer is protected by a per-table {@link ReentrantLock}.
 */
public class BufferingStreamIngester implements StreamIngester {

    private final FragmentStore store;
    private final TableDescriptorStore descriptorStore;
    private final int rowsPerFragment;

    /** Per-"ns/table" row buffer. */
    private final ConcurrentHashMap<String, List<Object[]>> buffers = new ConcurrentHashMap<>();
    /** Per-"ns/table" lock. */
    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    /** Per-"ns/table" next fragment ID counter. */
    private final ConcurrentHashMap<String, AtomicLong> nextFragId = new ConcurrentHashMap<>();

    public BufferingStreamIngester(FragmentStore store, TableDescriptorStore descriptorStore, int rowsPerFragment) {
        this.store = store;
        this.descriptorStore = descriptorStore;
        this.rowsPerFragment = rowsPerFragment;
    }

    private String bufKey(String ns, String table)  { return ns + "/" + table; }
    private ReentrantLock lockFor(String key)        { return locks.computeIfAbsent(key, k -> new ReentrantLock()); }

    @Override
    public void ingest(String namespace, String table, long timestampMs, Object[] values) throws MdbException {
        String key = bufKey(namespace, table);
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            // Prepend timestamp as first element
            Object[] row = new Object[values.length + 1];
            row[0] = timestampMs;
            System.arraycopy(values, 0, row, 1, values.length);

            List<Object[]> buf = buffers.computeIfAbsent(key, k -> new ArrayList<>());
            buf.add(row);

            if (buf.size() >= rowsPerFragment) {
                flushLocked(namespace, table, key);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void flush(String namespace, String table) throws MdbException {
        String key = bufKey(namespace, table);
        ReentrantLock lock = lockFor(key);
        lock.lock();
        try {
            flushLocked(namespace, table, key);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void flushAll() throws MdbException {
        for (String key : new ArrayList<>(buffers.keySet())) {
            String[] parts = key.split("/", 2);
            if (parts.length == 2) flush(parts[0], parts[1]);
        }
    }

    /** Must be called with the per-table lock held. */
    private void flushLocked(String namespace, String table, String key) throws MdbException {
        List<Object[]> buf = buffers.getOrDefault(key, List.of());
        if (buf.isEmpty()) return;

        // Drain
        List<Object[]> rows = new ArrayList<>(buf);
        buf.clear();

        // Load schema — use "" as snapshot (live)
        TableDescriptor td = descriptorStore.load("", namespace, table);
        List<ColumnDescriptor> cols = (td != null) ? td.columns() : defaultColumns(rows.get(0).length);

        // Get next fragment ID
        AtomicLong fragCounter = nextFragId.computeIfAbsent(key, k -> new AtomicLong(0));
        long fragId = fragCounter.getAndIncrement();

        // For each column, encode all row values and save as a fragment
        for (int c = 0; c < cols.size(); c++) {
            ColumnDescriptor col = cols.get(c);
            int totalSize = 0;
            List<byte[]> encodedValues = new ArrayList<>(rows.size());
            for (Object[] row : rows) {
                Object val = (c < row.length) ? row[c] : null;
                byte[] enc = encodeValue(col, val);
                encodedValues.add(enc);
                totalSize += enc.length;
            }

            // Build fragment: [rowCount(4 BE)][deletedBits(ceil(n/8))][entry0_len(4 BE)][entry0]...
            int rowCount = rows.size();
            int delBytes = (rowCount + 7) / 8;
            byte[] fragData = new byte[4 + delBytes + rowCount * 4 + totalSize];
            fragData[0] = (byte)(rowCount >> 24); fragData[1] = (byte)(rowCount >> 16);
            fragData[2] = (byte)(rowCount >> 8);  fragData[3] = (byte)rowCount;
            int pos = 4 + delBytes;
            for (byte[] enc : encodedValues) {
                int len = enc.length;
                fragData[pos] = (byte)(len >> 24); fragData[pos+1] = (byte)(len >> 16);
                fragData[pos+2] = (byte)(len >> 8); fragData[pos+3] = (byte)len;
                pos += 4;
                System.arraycopy(enc, 0, fragData, pos, len);
                pos += len;
            }

            FragmentId fid = new FragmentId("", namespace, table, col.name(), fragId);
            store.save(Fragment.uncompressed(fid, fragData));
        }
    }

    private byte[] encodeValue(ColumnDescriptor col, Object value) {
        if (value == null) return new byte[0];
        int size = ColumnValueEncoder.encodedSize(col.type(), value);
        byte[] buf = new byte[size];
        ColumnValueEncoder.encodeInto(new ByteSlice(buf), col.type(), value);
        return buf;
    }

    /** Fallback when no schema is available: treat all columns as LONG for timestamp + BYTE_ARRAY for rest. */
    private List<ColumnDescriptor> defaultColumns(int columnCount) {
        List<ColumnDescriptor> cols = new ArrayList<>();
        cols.add(ColumnDescriptor.builder("_ts", ColumnType.LONG).build());
        for (int i = 1; i < columnCount; i++) {
            cols.add(ColumnDescriptor.builder("_col" + i, ColumnType.BYTE_ARRAY).build());
        }
        return cols;
    }
}
