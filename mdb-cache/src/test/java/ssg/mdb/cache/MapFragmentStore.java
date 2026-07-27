package ssg.mdb.cache;

import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;
import ssg.mdb.api.FragmentStore;

import java.util.concurrent.ConcurrentHashMap;

/** Stub in-memory store for testing without native libraries. */
public class MapFragmentStore implements FragmentStore {
    public final ConcurrentHashMap<String, byte[]> data = new ConcurrentHashMap<>();
    public volatile int saveCount = 0;

    @Override public void save(Fragment f) { data.put(f.id().toPath(), f.data()); saveCount++; }
    @Override public Fragment load(FragmentId id) {
        byte[] d = data.get(id.toPath());
        return d == null ? null : Fragment.uncompressed(id, d);
    }
    @Override public void delete(FragmentId id) { data.remove(id.toPath()); }
    @Override public boolean exists(FragmentId id) { return data.containsKey(id.toPath()); }
    @Override public void close() {}
}
