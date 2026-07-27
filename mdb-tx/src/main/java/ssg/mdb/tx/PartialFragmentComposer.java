package ssg.mdb.tx;

import ssg.mdb.api.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

// Note: NoValue.INSTANCE is treated as PRESENT_ABSENT (FLAG_NO_VALUE) — no value written.

/**
 * Merges multiple partial fragments for the same fragment ID into a single
 * logical fragment, applying last-write-wins semantics per row.
 *
 * <p>Partial fragments are identified by a sequence number suffix:
 * stored as {@code <fragmentId>_p<seqNo>.sfrag} on disk.
 * The base fragment (if any) is stored as {@code <fragmentId>.sfrag}.
 *
 * <h3>Typed fragment data layout (fixed-size types)</h3>
 * <pre>
 * entry_0 ... entry_N-1
 * each entry = [1 byte present_flag][value_bytes (fixed)]
 * present_flag: 0=absent, 1=null, 2=has_value
 * </pre>
 *
 * <h3>Typed fragment data layout (variable-size types: TEXT, BYTE_ARRAY)</h3>
 * <pre>
 * [4 bytes LE N (row count)]
 * [N × 4 bytes LE entry_offset]
 * entries: [1 byte present_flag][4 bytes LE length][length bytes]
 * </pre>
 */
public final class PartialFragmentComposer {

    public static final byte PRESENT_ABSENT    = 0;
    public static final byte PRESENT_NULL      = 1;
    public static final byte PRESENT_HAS_VALUE = 2;

    /**
     * Compose all partial fragments for a given fragment ID.
     * Returns null if no data found.
     */
    public Fragment compose(FragmentStore store, long baseFragId, String snapshot,
                            String namespace, String table, String column,
                            ColumnDescriptor descriptor) throws MdbException {
        FragmentId baseId = new FragmentId(snapshot, namespace, table, column, baseFragId);
        Fragment base = store.load(baseId);

        // Load all partial fragments — they use IDs in a synthetic range.
        // By convention, partial fragments for baseFragId are stored with fragmentId
        // = baseFragId * 1000000 + seqNo (1-based). We scan for them.
        // Alternative: the store must support listing partial fragments.
        // For now, we use a simpler approach: we search for partial fragments
        // with IDs that encode seqNos. Since the API doesn't expose directory scanning
        // directly, we'll load fragments with partial IDs until we find none.
        // This is a pragmatic implementation — servers may override with direct FS access.
        List<Fragment> partials = loadPartials(store, baseFragId, snapshot, namespace, table, column);

        if (base == null && partials.isEmpty()) return null;

        // Build row map from base
        Map<Long, RowEntry> rows = new LinkedHashMap<>();
        if (base != null && base.isStructured()) {
            extractRows(base.data(), descriptor, base.meta().lastChangeMs(), rows, false);
        }

        // Apply partials in seqNo order (ascending = ascending lastChangeMs)
        for (Fragment partial : partials) {
            if (partial.isStructured()) {
                extractRows(partial.data(), descriptor, partial.meta().lastChangeMs(), rows, true);
            }
        }

        if (rows.isEmpty() && base == null) return null;

        // Compose final fragment data
        byte[] composedData = composeData(rows, descriptor);

        // Recompute min/max
        byte[] minValue = null, maxValue = null;
        for (RowEntry e : rows.values()) {
            if (e.value != null) {
                byte[] enc = ColumnValueEncoder.encode(e.value, descriptor.type());
                if (minValue == null || Arrays.compareUnsigned(enc, minValue) < 0) minValue = enc;
                if (maxValue == null || Arrays.compareUnsigned(enc, maxValue) > 0) maxValue = enc;
            }
        }

        long countAll = rows.size();
        long totalChangeMs = partials.isEmpty() && base != null ? base.meta().lastChangeMs()
                : partials.isEmpty() ? 0 : partials.get(partials.size() - 1).meta().lastChangeMs();

        StructuredFragmentMeta composedMeta = new StructuredFragmentMeta(
            minValue, maxValue, countAll, 0, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW,
            totalChangeMs, null);

        return Fragment.structured(baseId, composedData, composedMeta);
    }

    /** Load partial fragments. In this implementation uses sequential probing. */
    private List<Fragment> loadPartials(FragmentStore store, long baseFragId,
                                         String snapshot, String namespace, String table, String column)
            throws MdbException {
        List<Fragment> result = new ArrayList<>();
        // Partial fragment IDs: baseFragId*1_000_000 + seqNo (1, 2, 3, ...)
        // We probe up to a reasonable limit
        long seqBase = baseFragId * 1_000_000L;
        for (long seq = 1; seq <= 10_000; seq++) {
            FragmentId partialId = new FragmentId(snapshot, namespace, table, column, seqBase + seq);
            Fragment partial = store.load(partialId);
            if (partial == null) break; // stop at first gap
            if (partial.isStructured()
                    && partial.meta().state() == StructuredFragmentMeta.FragmentState.PARTIAL) {
                result.add(partial);
            }
        }
        // Sort by lastChangeMs ascending (last wins)
        result.sort(Comparator.comparingLong(f -> f.meta().lastChangeMs()));
        return result;
    }

    /** Extract rows from fragment data into the row map. */
    private void extractRows(byte[] data, ColumnDescriptor desc, long timestamp,
                              Map<Long, RowEntry> rows, boolean overwrite) {
        if (data == null || data.length == 0) return;
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY;
        if (variable) {
            extractVariableRows(data, desc, timestamp, rows, overwrite);
        } else {
            extractFixedRows(data, desc, timestamp, rows, overwrite);
        }
    }

    private void extractFixedRows(byte[] data, ColumnDescriptor desc, long timestamp,
                                   Map<Long, RowEntry> rows, boolean overwrite) {
        int entrySize = 1 + fixedValueSize(desc.type());
        int count = data.length / entrySize;
        for (int i = 0; i < count; i++) {
            int off = i * entrySize;
            byte flag = data[off];
            if (flag == PRESENT_ABSENT) continue;
            Object value = null;
            if (flag == PRESENT_HAS_VALUE) {
                byte[] encoded = Arrays.copyOfRange(data, off + 1, off + entrySize);
                value = ColumnValueEncoder.decode(encoded, desc.type());
            }
            long rowIdx = i;
            if (overwrite) {
                RowEntry existing = rows.get(rowIdx);
                if (existing == null || timestamp >= existing.timestamp) {
                    rows.put(rowIdx, new RowEntry(value, timestamp));
                }
            } else {
                rows.putIfAbsent(rowIdx, new RowEntry(value, timestamp));
            }
        }
    }

    private void extractVariableRows(byte[] data, ColumnDescriptor desc, long timestamp,
                                      Map<Long, RowEntry> rows, boolean overwrite) {
        if (data.length < 4) return;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int n = buf.getInt();
        if (n < 0 || n > 10_000_000) return;
        for (int i = 0; i < n; i++) {
            if (buf.remaining() < 4) break;
            int entryOff = buf.getInt();
            int savedPos = buf.position();
            // Seek to entry: skip the offset table first
            // offset is from start of entries section = 4 + n*4
            int entriesBase = 4 + n * 4;
            int absOff = entriesBase + entryOff;
            if (absOff >= data.length) continue;
            buf.position(absOff);
            if (buf.remaining() < 1) { buf.position(savedPos); continue; }
            byte flag = buf.get();
            Object value = null;
            if (flag == PRESENT_HAS_VALUE && buf.remaining() >= 4) {
                int len = buf.getInt();
                if (len >= 0 && buf.remaining() >= len) {
                    byte[] bytes = new byte[len];
                    buf.get(bytes);
                    value = ColumnValueEncoder.decode(bytes, desc.type());
                }
            }
            if (flag != PRESENT_ABSENT) {
                long rowIdx = i;
                if (overwrite) {
                    RowEntry existing = rows.get(rowIdx);
                    if (existing == null || timestamp >= existing.timestamp) {
                        rows.put(rowIdx, new RowEntry(value, timestamp));
                    }
                } else {
                    rows.putIfAbsent(rowIdx, new RowEntry(value, timestamp));
                }
            }
            buf.position(savedPos);
        }
    }

    private byte[] composeData(Map<Long, RowEntry> rows, ColumnDescriptor desc) {
        if (rows.isEmpty()) return new byte[0];
        boolean variable = desc.type() == ColumnType.TEXT || desc.type() == ColumnType.BYTE_ARRAY;
        if (variable) {
            return composeVariableData(rows, desc);
        } else {
            return composeFixedData(rows, desc);
        }
    }

    private byte[] composeFixedData(Map<Long, RowEntry> rows, ColumnDescriptor desc) {
        long maxRow = rows.keySet().stream().mapToLong(Long::longValue).max().orElse(-1);
        if (maxRow < 0) return new byte[0];
        int n = (int)(maxRow + 1);
        int entrySize = 1 + fixedValueSize(desc.type());
        byte[] out = new byte[n * entrySize];
        for (var e : rows.entrySet()) {
            int i = e.getKey().intValue();
            int off = i * entrySize;
            RowEntry row = e.getValue();
            if (row.value instanceof NoValue) {
                out[off] = PRESENT_ABSENT; // FLAG_NO_VALUE
            } else if (row.value == null) {
                out[off] = PRESENT_NULL;
            } else {
                out[off] = PRESENT_HAS_VALUE;
                byte[] enc = ColumnValueEncoder.encode(row.value, desc.type());
                System.arraycopy(enc, 0, out, off + 1, Math.min(enc.length, entrySize - 1));
            }
        }
        return out;
    }

    private byte[] composeVariableData(Map<Long, RowEntry> rows, ColumnDescriptor desc) {
        long maxRow = rows.keySet().stream().mapToLong(Long::longValue).max().orElse(-1);
        if (maxRow < 0) return new byte[0];
        int n = (int)(maxRow + 1);
        // Encode each entry's bytes
        List<byte[]> entries = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            RowEntry row = rows.get((long) i);
            if (row == null || row.value instanceof NoValue) {
                entries.add(new byte[]{ PRESENT_ABSENT });
            } else if (row.value == null) {
                entries.add(new byte[]{ PRESENT_NULL });
            } else {
                byte[] valBytes = ColumnValueEncoder.encode(row.value, desc.type());
                ByteBuffer eb = ByteBuffer.allocate(1 + 4 + valBytes.length).order(ByteOrder.LITTLE_ENDIAN);
                eb.put(PRESENT_HAS_VALUE);
                eb.putInt(valBytes.length);
                eb.put(valBytes);
                entries.add(eb.array());
            }
        }
        // Compute offsets
        int[] offsets = new int[n];
        int off = 0;
        for (int i = 0; i < n; i++) { offsets[i] = off; off += entries.get(i).length; }
        int totalEntryBytes = off;
        ByteBuffer out = ByteBuffer.allocate(4 + n * 4 + totalEntryBytes).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(n);
        for (int o : offsets) out.putInt(o);
        for (byte[] e : entries) out.put(e);
        return out.array();
    }

    private int fixedValueSize(ColumnType type) {
        return switch (type) {
            case BOOLEAN -> 1;
            case BYTE -> 1;
            case CHAR -> 2;
            case INT -> 4;
            case LONG, DOUBLE, REFERENCE -> 8;
            default -> 8; // fallback
        };
    }

    private record RowEntry(Object value, long timestamp) {}
}
