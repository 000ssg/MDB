package ssg.mdb.core;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maintains the logical schema: namespaces → tables → columns.
 */
public class NamespaceRegistry {

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, List<String>>> schema
            = new ConcurrentHashMap<>();

    public void addNamespace(String namespace) {
        schema.putIfAbsent(namespace, new ConcurrentHashMap<>());
    }

    public void addTable(String namespace, String table) {
        schema.computeIfAbsent(namespace, k -> new ConcurrentHashMap<>()).putIfAbsent(table, new ArrayList<>());
    }

    public void addColumn(String namespace, String table, String column) {
        schema.computeIfAbsent(namespace, k -> new ConcurrentHashMap<>())
              .computeIfAbsent(table, k -> new ArrayList<>()).add(column);
    }

    public void removeNamespace(String namespace) { schema.remove(namespace); }

    public void removeTable(String namespace, String table) {
        var tables = schema.get(namespace);
        if (tables != null) tables.remove(table);
    }

    public List<String> namespaces() { return new ArrayList<>(schema.keySet()); }

    public List<String> tables(String namespace) {
        var tables = schema.get(namespace);
        return tables == null ? List.of() : new ArrayList<>(tables.keySet());
    }

    public List<String> columns(String namespace, String table) {
        var tables = schema.get(namespace);
        if (tables == null) return List.of();
        var cols = tables.get(table);
        return cols == null ? List.of() : Collections.unmodifiableList(cols);
    }

    public boolean hasNamespace(String namespace) { return schema.containsKey(namespace); }

    public boolean hasTable(String namespace, String table) {
        var tables = schema.get(namespace);
        return tables != null && tables.containsKey(table);
    }
}
