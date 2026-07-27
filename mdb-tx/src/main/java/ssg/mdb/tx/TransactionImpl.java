package ssg.mdb.tx;

import ssg.mdb.api.FragmentId;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Mutable transaction state, package-private. */
final class TransactionImpl implements Transaction {

    private final String id;
    private final String baseSnapshot;
    private final Transaction parent;
    private final long startVersion;
    private final Set<FragmentId> written = ConcurrentHashMap.newKeySet();

    TransactionImpl(String id, String baseSnapshot, Transaction parent, long startVersion) {
        this.id = id;
        this.baseSnapshot = baseSnapshot;
        this.parent = parent;
        this.startVersion = startVersion;
    }

    @Override public String id() { return id; }
    @Override public String txSnapshot() { return "_tx_" + id + "_v" + startVersion; }
    @Override public String baseSnapshot() { return baseSnapshot; }
    @Override public Transaction parent() { return parent; }
    @Override public long startVersion() { return startVersion; }
    @Override public Set<FragmentId> writtenFragments() { return Collections.unmodifiableSet(written); }

    void recordWrite(FragmentId id) { written.add(id); }
}
