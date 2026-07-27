package ssg.mdb.sql.core;

import ssg.mdb.api.*;
import ssg.mdb.sql.api.SchemaEditor;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link SchemaEditor} backed by a {@link TableDescriptorStore} and {@link FragmentStore}.
 */
public class MdbSchemaEditor implements SchemaEditor {

    private final TableDescriptorStore descriptorStore;
    private final FragmentStore store;

    public MdbSchemaEditor(TableDescriptorStore descriptorStore, FragmentStore store) {
        this.descriptorStore = descriptorStore;
        this.store = store;
    }

    @Override
    public void createTable(String snapshot, String namespace, String table, TableDescriptor descriptor) throws MdbException {
        descriptorStore.save(snapshot, descriptor);
    }

    @Override
    public void dropTable(String snapshot, String namespace, String table) throws MdbException {
        store.drop(DropRequest.dropTable(snapshot, namespace, table));
    }

    @Override
    public void addColumn(String snapshot, String namespace, String table, ColumnDescriptor column) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, namespace, table);
        if (td == null) throw new MdbException("Table not found: " + namespace + "." + table);
        List<ColumnDescriptor> cols = new ArrayList<>(td.columns());
        cols.add(column);
        descriptorStore.save(snapshot, new TableDescriptor(namespace, table, cols));
    }

    @Override
    public void dropColumn(String snapshot, String namespace, String table, String columnName) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, namespace, table);
        if (td == null) throw new MdbException("Table not found: " + namespace + "." + table);
        List<ColumnDescriptor> cols = td.columns().stream()
            .filter(c -> !c.name().equals(columnName))
            .toList();
        descriptorStore.save(snapshot, new TableDescriptor(namespace, table, cols));
    }

    @Override
    public void renameColumn(String snapshot, String namespace, String table, String oldName, String newName) throws MdbException {
        TableDescriptor td = descriptorStore.load(snapshot, namespace, table);
        if (td == null) throw new MdbException("Table not found: " + namespace + "." + table);
        List<ColumnDescriptor> cols = td.columns().stream().map(c -> {
            if (!c.name().equals(oldName)) return c;
            return ColumnDescriptor.builder(newName, c.type())
                .nullable(c.nullable())
                .defaultValue(c.defaultValue())
                .maxLength(c.maxLength() != null ? c.maxLength() : 0)
                .pattern(c.pattern())
                .minValue(c.minValue())
                .maxValue(c.maxValue())
                .rowBits(c.rowBits())
                .maxBytes(c.maxBytes() != null ? c.maxBytes() : 0)
                .indexed(c.indexed())
                .unique(c.unique())
                .compositeUnique(c.compositeUnique())
                .cascadeDelete(c.cascadeDelete())
                .scale(c.scale())
                .precision(c.precision())
                .sqlTypeName(c.sqlTypeName())
                .build();
        }).toList();
        descriptorStore.save(snapshot, new TableDescriptor(namespace, table, cols));
    }
}
