package ssg.mdb.distributed.core;

import ssg.mdb.api.*;
import ssg.mdb.api.TemporaryNamespace;
import ssg.mdb.distributed.api.RemoteCommitException;
import ssg.mdb.distributed.api.RemoteCommitResult;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;

/**
 * A {@link FileFragmentStore} variant that intercepts {@link #commitDelta} to push the delta
 * to the master node instead of committing locally.
 *
 * <p>All reads and saves operate on the local replica as normal.
 * Vacuum operations are blocked — only the master may vacuum.
 */
public final class RemoteFragmentStore extends FileFragmentStore {

    private final MasterChannel masterChannel;
    private final Path basePath;

    public RemoteFragmentStore(Path basePath, MasterChannel masterChannel) {
        super(basePath);
        this.basePath = basePath;
        this.masterChannel = masterChannel;
    }

    /**
     * Override commitDelta to push the delta to the master.
     *
     * <p>The tx snapshot directory already contains all modified fragments on disk.
     * This method serialises and ships them to the master, then returns the master's
     * merged snapshot name, or throws on conflict.
     *
     * @param txSnapshot     name of the tx snapshot directory
     * @param targetSnapshot snapshot to merge into (e.g. "_live")
     * @return the merged snapshot name on the master
     * @throws RemoteCommitException if the master rejects the delta (conflict or error)
     * @throws MdbException          on local I/O error
     */
    @Override
    public String commitDelta(String txSnapshot, String targetSnapshot) throws MdbException {
        Path txDir = basePath.resolve(txSnapshot);
        Path filteredDir = filterTempNamespace(txDir);
        try {
            RemoteCommitResult result;
            try {
                result = masterChannel.pushDelta(filteredDir, targetSnapshot);
            } catch (IOException e) {
                throw new RemoteCommitException("master unreachable: " + e.getMessage(), e);
            }

            if (!result.success()) {
                throw new RemoteCommitException(result);
            }

            return result.mergedSnapshotName();
        } finally {
            if (!filteredDir.equals(txDir)) {
                // delete the temporary filtered copy
                try (var walk = Files.walk(filteredDir)) {
                    walk.sorted(Comparator.reverseOrder())
                        .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
                } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Returns a copy of txDir with _temp namespace directory excluded.
     * If txDir has no _temp subdirectory, returns txDir unchanged (no copy).
     */
    private static Path filterTempNamespace(Path txDir) throws MdbException {
        Path tempNsDir = txDir.resolve(TemporaryNamespace.NAME);
        if (!Files.exists(tempNsDir)) {
            return txDir; // nothing to filter
        }
        // Copy txDir to a sibling temp directory, excluding _temp/
        Path filteredDir = txDir.getParent().resolve(txDir.getFileName() + "_filtered");
        try {
            Files.createDirectories(filteredDir);
            try (var walk = Files.walk(txDir)) {
                for (Path src : (Iterable<Path>) walk::iterator) {
                    Path rel = txDir.relativize(src);
                    // Skip any path whose first component is _temp
                    if (rel.getNameCount() > 0 && rel.getName(0).toString().equals(TemporaryNamespace.NAME)) {
                        continue;
                    }
                    Path dest = filteredDir.resolve(rel);
                    if (Files.isDirectory(src)) {
                        Files.createDirectories(dest);
                    } else {
                        Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } catch (IOException e) {
            throw new MdbStorageException("failed to filter _temp namespace: " + e.getMessage(), e);
        }
        return filteredDir;
    }

    /**
     * Vacuum is master-only.
     *
     * @throws UnsupportedOperationException always
     */
    @Override
    public VacuumResult vacuum(VacuumRequest request) throws MdbException {
        throw new UnsupportedOperationException(
                "Vacuum may only be performed on the MASTER node. "
                + "This is a REMOTE node.");
    }
}
