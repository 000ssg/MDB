package ssg.mdb.jni;

import ssg.mdb.api.*;
import ssg.mdb.jni.events.FragmentLoadEvent;
import ssg.mdb.jni.events.FragmentSaveEvent;

/**
 * {@link FragmentStore} backed by JNI calls to the C++ fragment store.
 */
public class JniFragmentStore implements FragmentStore {

    private final String basePath;
    private final int compressionModeCode;
    private final int algorithmCode;

    public JniFragmentStore(MdbConfig config) {
        this.basePath = config.baseDirectory();
        this.compressionModeCode = config.compressionMode().ordinal();
        this.algorithmCode = config.algorithm().ordinal();
    }

    @Override
    public void save(Fragment fragment) throws MdbStorageException {
        FragmentSaveEvent evt = new FragmentSaveEvent();
        evt.begin();
        try {
            FragmentId id = fragment.id();
            int rc = MdbNative.save(basePath,
                    id.snapshot(), id.namespace(), id.table(), id.column(), id.fragmentId(),
                    fragment.data(), fragment.data().length, compressionModeCode, algorithmCode);
            if (rc != 0) throw new MdbStorageException("JNI save failed rc=" + rc + " for " + id.toPath());
            evt.mode = "JNI";
            evt.fragmentPath = id.toPath();
            evt.dataBytes = fragment.data().length;
            evt.compressed = (compressionModeCode == 0);
        } finally {
            evt.commit();
        }
    }

    @Override
    public Fragment load(FragmentId id) throws MdbStorageException {
        FragmentLoadEvent evt = new FragmentLoadEvent();
        evt.begin();
        try {
            byte[] data = MdbNative.load(basePath,
                    id.snapshot(), id.namespace(), id.table(), id.column(), id.fragmentId(),
                    compressionModeCode, algorithmCode);
            evt.mode = "JNI";
            evt.fragmentPath = id.toPath();
            evt.dataBytes = data != null ? data.length : 0;
            evt.found = data != null;
            return data == null ? null : Fragment.uncompressed(id, data);
        } finally {
            evt.commit();
        }
    }

    @Override
    public void delete(FragmentId id) throws MdbStorageException {
        int rc = MdbNative.delete(basePath, id.snapshot(), id.namespace(), id.table(), id.column(), id.fragmentId());
        if (rc != 0) throw new MdbStorageException("JNI delete failed rc=" + rc + " for " + id.toPath());
    }

    @Override
    public boolean exists(FragmentId id) throws MdbStorageException {
        return MdbNative.exists(basePath, id.snapshot(), id.namespace(), id.table(), id.column(), id.fragmentId()) != 0;
    }

    @Override
    public void close() {}
}
