package ssg.mdb.core;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** Tracks existing snapshot names. */
public class SnapshotRegistry {

    private final List<String> snapshots = new CopyOnWriteArrayList<>();

    public void addSnapshot(String name) { if (!snapshots.contains(name)) snapshots.add(name); }
    public void removeSnapshot(String name) { snapshots.remove(name); }
    public List<String> snapshots() { return Collections.unmodifiableList(snapshots); }
    public boolean hasSnapshot(String name) { return snapshots.contains(name); }
}
