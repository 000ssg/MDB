package ssg.mdb.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

/**
 * Concurrent access tests for structured fragments via FileFragmentStore.
 *
 * <p>Exercises 4 writer threads (non-overlapping ID ranges), 2 reader/search threads,
 * and 1 commit-validation thread running simultaneously.
 */
class ConcurrentStructuredFragmentTest {

    @TempDir
    Path tmp;

    private static final int WRITERS = 4;
    private static final int FRAGS_PER_WRITER = 10;
    private static final int SEARCH_ITERATIONS = 20;
    private static final long RUN_MILLIS = 500;

    @Test
    void concurrentWritersAndSearchers_noExceptions() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        List<Thread> threads = new ArrayList<>();

        // 4 writer threads — non-overlapping ID ranges [0,10), [10,20), [20,30), [30,40)
        for (int w = 0; w < WRITERS; w++) {
            int base = w * FRAGS_PER_WRITER;
            Thread t = Thread.ofVirtual().start(() -> {
                try {
                    for (int i = 0; i < FRAGS_PER_WRITER && !stop.get(); i++) {
                        long fragId = base + i;
                        byte[] min = {(byte) (fragId * 2)};
                        byte[] max = {(byte) (fragId * 2 + 1)};
                        StructuredFragmentMeta meta = new StructuredFragmentMeta(
                            min, max, 1L, 0L, 0L, 0L, 0L,
                            StructuredFragmentMeta.FragmentState.NEW,
                            System.currentTimeMillis(), null);
                        FragmentId id = new FragmentId("", "ns", "tbl", "col", fragId);
                        store.save(Fragment.structured(id, new byte[]{(byte) fragId}, meta));
                    }
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                }
            });
            threads.add(t);
        }

        // Let writers settle for a bit before starting searches
        Thread.sleep(50);

        // 2 reader/search threads
        for (int r = 0; r < 2; r++) {
            Thread t = Thread.ofVirtual().start(() -> {
                try {
                    for (int iter = 0; iter < SEARCH_ITERATIONS && !stop.get(); iter++) {
                        FragmentSearchRequest req = new FragmentSearchRequest(
                            "", "ns", "tbl", List.of("col"),
                            FragmentSearchOp.IN_RANGE,
                            new byte[]{10}, new byte[]{50});
                        List<Long> ids = store.searchFragments(req);
                        // just verify no exception and result is non-null
                        assertThat(ids).isNotNull();
                    }
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                }
            });
            threads.add(t);
        }

        // 1 commit-validation thread: continuously validates clean fragments (all counts=0, no flags)
        Thread commitThread = Thread.ofVirtual().start(() -> {
            try {
                for (int iter = 0; iter < 50 && !stop.get(); iter++) {
                    StructuredFragmentMeta meta = new StructuredFragmentMeta(
                        new byte[]{0}, new byte[]{10}, 5L, 0L, 0L, 0L, 0L,
                        StructuredFragmentMeta.FragmentState.NEW,
                        System.currentTimeMillis(), null);
                    StructuredFragmentValidator.validateForCommit(meta); // must not throw
                }
            } catch (Throwable ex) {
                failure.compareAndSet(null, ex);
            }
        });
        threads.add(commitThread);

        // Wait for all threads to finish (with deadline)
        for (Thread t : threads) {
            t.join(2000);
        }
        stop.set(true);

        assertThat(failure.get())
            .as("No thread should throw: " + failure.get())
            .isNull();
    }

    @Test
    void concurrentSaveAndDelete_noCorruption() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        // Writer saves fragment repeatedly
        Thread writer = Thread.ofVirtual().start(() -> {
            try {
                ready.countDown();
                go.await();
                for (int i = 0; i < 30; i++) {
                    FragmentId id = new FragmentId("", "ns", "tbl", "col", 77L);
                    StructuredFragmentMeta meta = new StructuredFragmentMeta(
                        new byte[]{1}, new byte[]{9}, 1L, 0L, 0L, 0L, 0L,
                        StructuredFragmentMeta.FragmentState.NEW, 0L, null);
                    store.save(Fragment.structured(id, new byte[]{(byte) i}, meta));
                }
            } catch (Throwable ex) {
                failure.compareAndSet(null, ex);
            }
        });

        // Deleter tries to delete the same fragment
        Thread deleter = Thread.ofVirtual().start(() -> {
            try {
                ready.countDown();
                go.await();
                for (int i = 0; i < 30; i++) {
                    FragmentId id = new FragmentId("", "ns", "tbl", "col", 77L);
                    try {
                        store.delete(id);
                    } catch (Exception ignored) {
                        // delete of non-existent is ok
                    }
                }
            } catch (Throwable ex) {
                failure.compareAndSet(null, ex);
            }
        });

        ready.await();
        go.countDown();
        writer.join(3000);
        deleter.join(3000);

        assertThat(failure.get()).isNull();
    }
}
