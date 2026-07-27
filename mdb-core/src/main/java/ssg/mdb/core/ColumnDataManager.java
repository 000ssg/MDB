package ssg.mdb.core;

import ssg.mdb.api.*;

import java.util.ArrayList;
import java.util.List;

/**
 * High-level fragment read/write API. Splits column data into fragments and reassembles them.
 */
public class ColumnDataManager {

    private final FragmentStore store;
    private final FragmentRegistry registry;
    private final int rowsPerFragment;

    public ColumnDataManager(FragmentStore store, FragmentRegistry registry, int rowsPerFragment) {
        this.store = store;
        this.registry = registry;
        this.rowsPerFragment = rowsPerFragment;
    }

    public void writeColumn(String namespace, String table, String column,
                            byte[] allRows, int rowSizeBytes) throws MdbException {
        writeColumn("", namespace, table, column, allRows, rowSizeBytes);
    }

    public void writeColumn(String snapshot, String namespace, String table, String column,
                            byte[] allRows, int rowSizeBytes) throws MdbException {
        int totalRows = allRows.length / rowSizeBytes;
        int fragmentCount = (totalRows + rowsPerFragment - 1) / rowsPerFragment;
        for (int f = 0; f < fragmentCount; f++) {
            int start = f * rowsPerFragment * rowSizeBytes;
            int end = Math.min(start + rowsPerFragment * rowSizeBytes, allRows.length);
            byte[] fragData = new byte[end - start];
            System.arraycopy(allRows, start, fragData, 0, fragData.length);
            FragmentId id = new FragmentId(snapshot, namespace, table, column, f);
            store.save(Fragment.uncompressed(id, fragData));
            registry.register(id);
        }
    }

    public byte[] readColumn(String namespace, String table, String column) throws MdbException {
        return readColumn("", namespace, table, column);
    }

    public byte[] readColumn(String snapshot, String namespace, String table, String column)
            throws MdbException {
        List<Long> indices = registry.fragmentIndices(snapshot, namespace, table, column);
        List<byte[]> parts = new ArrayList<>();
        int total = 0;
        for (long idx : indices) {
            Fragment frag = store.load(new FragmentId(snapshot, namespace, table, column, idx));
            if (frag != null) {
                parts.add(frag.data());
                total += frag.data().length;
            }
        }
        byte[] result = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }

    public void deleteColumn(String snapshot, String namespace, String table, String column)
            throws MdbException {
        List<Long> indices = new ArrayList<>(registry.fragmentIndices(snapshot, namespace, table, column));
        for (long idx : indices) {
            FragmentId id = new FragmentId(snapshot, namespace, table, column, idx);
            store.delete(id);
            registry.unregister(id);
        }
    }
}
