package ssg.mdb.core;

import ssg.mdb.api.FragmentId;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thread-safe registry tracking which fragments exist per column.
 */
public class FragmentRegistry {

    private final ConcurrentHashMap<String, List<Long>> index = new ConcurrentHashMap<>();

    public void register(FragmentId id) {
        index.computeIfAbsent(key(id), k -> new CopyOnWriteArrayList<>()).add(id.fragmentId());
    }

    public void unregister(FragmentId id) {
        List<Long> list = index.get(key(id));
        if (list != null) list.remove(id.fragmentId());
    }

    public void unregisterAll(String snapshot, String namespace, String table, String column) {
        index.remove(key(snapshot, namespace, table, column));
    }

    public List<Long> fragmentIndices(String snapshot, String namespace, String table, String column) {
        return Collections.unmodifiableList(
                index.getOrDefault(key(snapshot, namespace, table, column), List.of()));
    }

    public int fragmentCount(String snapshot, String namespace, String table, String column) {
        return index.getOrDefault(key(snapshot, namespace, table, column), List.of()).size();
    }

    public boolean hasFragment(FragmentId id) {
        List<Long> list = index.get(key(id));
        return list != null && list.contains(id.fragmentId());
    }

    private static String key(FragmentId id) {
        return key(id.snapshot(), id.namespace(), id.table(), id.column());
    }

    private static String key(String snapshot, String namespace, String table, String column) {
        return snapshot + ":" + namespace + ":" + table + ":" + column;
    }
}
