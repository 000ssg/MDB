package ssg.mdb.server;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Coarse per-(snapshot,namespace,table) read-write lock.
 *
 * <p>Vacuum acquires write locks on all affected tables before any I/O.
 * Normal fragment operations acquire read locks (shared, non-blocking between readers).
 *
 * <p>Lock keys are sorted before acquisition to prevent deadlock when locking multiple tables.
 */
public final class TableLockManager {

    private final ConcurrentHashMap<String, ReentrantReadWriteLock> locks = new ConcurrentHashMap<>();

    private ReentrantReadWriteLock lockFor(String snapshot, String namespace, String table) {
        String key = snapshot + "/" + namespace + "/" + table;
        return locks.computeIfAbsent(key, k -> new ReentrantReadWriteLock());
    }

    public void lockWrite(String snapshot, String namespace, String table) {
        lockFor(snapshot, namespace, table).writeLock().lock();
    }

    public void unlockWrite(String snapshot, String namespace, String table) {
        lockFor(snapshot, namespace, table).writeLock().unlock();
    }

    public void lockRead(String snapshot, String namespace, String table) {
        lockFor(snapshot, namespace, table).readLock().lock();
    }

    public void unlockRead(String snapshot, String namespace, String table) {
        lockFor(snapshot, namespace, table).readLock().unlock();
    }

    /**
     * Acquire write locks on multiple tables in sorted order to prevent deadlock.
     */
    public void lockWriteAll(String snapshot, String namespace, Collection<String> tables) {
        List<String> sorted = new ArrayList<>(tables);
        Collections.sort(sorted);
        for (String table : sorted) {
            lockFor(snapshot, namespace, table).writeLock().lock();
        }
    }

    /**
     * Release write locks on multiple tables (order doesn't matter for unlock).
     */
    public void unlockWriteAll(String snapshot, String namespace, Collection<String> tables) {
        for (String table : tables) {
            ReentrantReadWriteLock lock = locks.get(snapshot + "/" + namespace + "/" + table);
            if (lock != null) lock.writeLock().unlock();
        }
    }
}
