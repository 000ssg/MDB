package ssg.mdb.server;

import ssg.mdb.api.*;
import ssg.mdb.core.JsonTableDescriptorStore;

import java.nio.file.Path;

/**
 * Server-side {@link TableDescriptorStore} backed by JSON files.
 * Delegates to {@link JsonTableDescriptorStore}.
 *
 * <p>Schema files are stored at:
 * {@code <basePath>/<snapshot>/<namespace>/<table>/_schema.json}
 */
public class FileTableDescriptorStore implements TableDescriptorStore {

    private final JsonTableDescriptorStore delegate;

    public FileTableDescriptorStore(Path basePath) {
        this.delegate = new JsonTableDescriptorStore(basePath);
    }

    @Override
    public TableDescriptor load(String snapshot, String namespace, String table) throws MdbException {
        return delegate.load(snapshot, namespace, table);
    }

    @Override
    public void save(String snapshot, TableDescriptor descriptor) throws MdbException {
        delegate.save(snapshot, descriptor);
    }
}
