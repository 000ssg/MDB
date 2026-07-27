package ssg.mdb.sql.core;

import ssg.mdb.api.*;
import ssg.mdb.sql.api.SchemaView;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.stream.Stream;

/**
 * {@link SchemaView} backed by a {@link TableDescriptorStore} and a filesystem path for namespace/table discovery.
 */
public class MdbSchemaView implements SchemaView {

    private final TableDescriptorStore descriptorStore;
    private final Path snapshotBasePath;

    public MdbSchemaView(TableDescriptorStore descriptorStore, Path snapshotBasePath) {
        this.descriptorStore = descriptorStore;
        this.snapshotBasePath = snapshotBasePath;
    }

    @Override
    public List<String> namespaces(String snapshot) throws MdbException {
        String snapshotDir = (snapshot == null || snapshot.isBlank()) ? "_live" : snapshot;
        Path snapPath = snapshotBasePath.resolve(snapshotDir);
        if (!Files.exists(snapPath)) return List.of();
        try (Stream<Path> dirs = Files.list(snapPath)) {
            return dirs.filter(Files::isDirectory)
                       .map(p -> p.getFileName().toString())
                       .filter(name -> !name.startsWith("_"))
                       .sorted()
                       .toList();
        } catch (IOException e) {
            throw new MdbException("Failed to list namespaces in " + snapPath, e);
        }
    }

    @Override
    public List<String> tables(String snapshot, String namespace) throws MdbException {
        String snapshotDir = (snapshot == null || snapshot.isBlank()) ? "_live" : snapshot;
        Path nsPath = snapshotBasePath.resolve(snapshotDir).resolve(namespace);
        if (!Files.exists(nsPath)) return List.of();
        try (Stream<Path> dirs = Files.list(nsPath)) {
            return dirs.filter(Files::isDirectory)
                       .map(p -> p.getFileName().toString())
                       .filter(name -> !name.startsWith("_"))
                       .sorted()
                       .toList();
        } catch (IOException e) {
            throw new MdbException("Failed to list tables in " + nsPath, e);
        }
    }

    @Override
    public TableDescriptor descriptor(String snapshot, String namespace, String table) throws MdbException {
        return descriptorStore.load(snapshot, namespace, table);
    }

    @Override
    public List<ColumnDescriptor> columns(String snapshot, String namespace, String table) throws MdbException {
        TableDescriptor td = descriptor(snapshot, namespace, table);
        if (td == null) return List.of();
        return td.columns();
    }

    @Override
    public ColumnDescriptor column(String snapshot, String namespace, String table, String columnName) throws MdbException {
        TableDescriptor td = descriptor(snapshot, namespace, table);
        if (td == null) return null;
        return td.column(columnName);
    }
}
