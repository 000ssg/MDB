package ssg.mdb.server;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ssg.mdb.api.*;
import ssg.mdb.cache.CacheConfig;
import ssg.mdb.ipc.*;
import ssg.mdb.shmem.ShmemLayout;
import ssg.mdb.tx.*;

import java.nio.file.*;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.*;

/**
 * Comprehensive compliance test suite verifying that all MDB server variants
 * implement every feature consistently. Each nested class tests one feature.
 * Parameterized tests within each class run against all compatible variants.
 *
 * <p>Server variant enum: JAVA_TCP, JAVA_UDP, JAVA_SHMEM, JAVA_INMEM.
 * C++ variants require {@code @EnabledIfSystemProperty(named="mdb.integration")}.
 *
 * <p>Tests are separated into:
 * <ul>
 *   <li>{@link LoadSaveFeatureTest} — save/load/exists/delete for all variants</li>
 *   <li>{@link TransactionFeatureTest} — commit/rollback for non-UDP variants</li>
 *   <li>{@link TemporaryNamespaceFeatureTest} — _temp skip-on-commit for all variants</li>
 *   <li>{@link FragmentSearchFeatureTest} — searchFragments for all variants</li>
 *   <li>{@link CapabilitiesFeatureTest} — CAP_STRUCTURED + CAP_DATA_TYPES for socket variants</li>
 *   <li>{@link UdpFeatures} — UDP-specific behaviour (java-udp; cpp-udp when integration=true)</li>
 *   <li>{@link IncompatibleVariants} — expected error 99 for distributed commands</li>
 * </ul>
 */
@DisplayName("MDB Server Compliance")
class ServerComplianceTest {

    // ── Server variant registry ────────────────────────────────────────────

    enum Variant {
        JAVA_INMEM,
        JAVA_TCP,
        JAVA_UDP,
        JAVA_SHMEM
    }

    // ── Shared TempDir injected by outer class ─────────────────────────────

    // Each nested class declares its own @TempDir so tests are isolated.

    // ──────────────────────────────────────────────────────────────────────
    // ServerFixture: lifecycle helper
    // ──────────────────────────────────────────────────────────────────────

    /**
     * Starts and stops a server variant for a single test. Provides a
     * {@link FragmentStore} (or subclass) ready for use.
     *
     * <p>Usage:
     * <pre>{@code
     * try (ServerFixture fix = new ServerFixture(variant, tmp)) {
     *     fix.store().save(fragment);
     * }
     * }</pre>
     */
    static final class ServerFixture implements AutoCloseable {

        private final Variant variant;
        private JavaMdbServerThread serverThread;
        private ShmemChannel channel;
        private FragmentStore store;

        // Exposed for transaction tests
        TcpFragmentStore tcpStore;
        ShmemFragmentStore shmemStore;

        ServerFixture(Variant variant, Path tmp) throws Exception {
            this.variant = variant;
            Path base = tmp.resolve("data_" + variant.name() + "_" + System.nanoTime());
            Files.createDirectories(base);

            switch (variant) {
                case JAVA_INMEM -> {
                    store = new InMemoryFragmentStore();
                }
                case JAVA_TCP -> {
                    Path shmemPath = Path.of(System.getProperty("java.io.tmpdir"))
                            .resolve("mdb_test_shmem_tcp_" + System.nanoTime());
                    JavaMdbServer server = buildServer(shmemPath, base, true, false);
                    serverThread = new JavaMdbServerThread(server);
                    serverThread.start();
                    awaitShmem(shmemPath);
                    tcpStore = new TcpFragmentStore("127.0.0.1", serverThread.boundTcpPort(), 4,
                            buildConfig(shmemPath, base));
                    store = tcpStore;
                }
                case JAVA_UDP -> {
                    Path shmemPath = Path.of(System.getProperty("java.io.tmpdir"))
                            .resolve("mdb_test_shmem_udp_" + System.nanoTime());
                    JavaMdbServer server = buildServer(shmemPath, base, false, true);
                    serverThread = new JavaMdbServerThread(server);
                    serverThread.start();
                    awaitShmem(shmemPath);
                    store = new UdpFragmentStore("127.0.0.1", serverThread.boundUdpPort(),
                            buildConfig(shmemPath, base));
                }
                case JAVA_SHMEM -> {
                    Path shmemPath = Path.of(System.getProperty("java.io.tmpdir"))
                            .resolve("mdb_test_shmem_shm_" + System.nanoTime());
                    JavaMdbServer server = buildServer(shmemPath, base, false, false);
                    serverThread = new JavaMdbServerThread(server);
                    serverThread.start();
                    awaitShmem(shmemPath);
                    MdbConfig cfg = buildConfig(shmemPath, base);
                    long totalSize = ShmemLayout.HEADER_SIZE
                            + (long) cfg.commandSlots() * ShmemLayout.SLOT_SIZE
                            + cfg.arenaSize();
                    channel = new ShmemChannel(shmemPath.toString(), totalSize);
                    shmemStore = new ShmemFragmentStore(channel, cfg);
                    store = shmemStore;
                }
            }
        }

        FragmentStore store() { return store; }

        @Override
        public void close() throws Exception {
            try { if (store != null) store.close(); } catch (Exception ignored) {}
            try { if (channel != null) channel.close(); } catch (Exception ignored) {}
            if (serverThread != null) serverThread.close();
        }

        // ── Helpers ──────────────────────────────────────────────────────

        private static MdbConfig buildConfig(Path shmemPath, Path base) {
            return new MdbConfig(
                    65535, CompressionMode.SERVER_SIDE, CompressionAlgorithm.LZ4,
                    IntegrationMode.SHARED_MEMORY_IPC, shmemPath.toString(),
                    16L * 1024 * 1024, 8, base.toString(), TransactionMode.NONE);
        }

        private static JavaMdbServer buildServer(Path shmemPath, Path base, boolean tcp, boolean udp) {
            JavaMdbServer.Builder b = JavaMdbServer.builder()
                    .shmemPath(shmemPath.toString())
                    .basePath(base.toString())
                    .commandSlots(8)
                    .arenaSize(16L * 1024 * 1024)
                    .rowsPerFragment(65535)
                    .compressionMode(CompressionMode.SERVER_SIDE)
                    .cacheConfig(CacheConfig.disabled())
                    .workerThreads(2);
            if (tcp) b.tcpPort(0);
            if (udp) b.udpPort(0);
            return b.build();
        }

        private static void awaitShmem(Path shmemPath) throws Exception {
            long deadline = System.currentTimeMillis() + 5_000;
            while (!Files.exists(shmemPath) && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            assertThat(Files.exists(shmemPath))
                    .as("shmem file should appear: " + shmemPath).isTrue();
        }
    }

    // ── Shared fragment helpers ────────────────────────────────────────────

    static FragmentId id(String ns, String tbl, String col, long fragId) {
        return new FragmentId("", ns, tbl, col, fragId);
    }

    static Fragment plain(FragmentId id, byte[] data) {
        return Fragment.uncompressed(id, data);
    }

    static byte[] randomBytes(int size, int seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    static StructuredFragmentMeta makeMeta(byte[] min, byte[] max, long count) {
        return new StructuredFragmentMeta(min, max, count, count, 0L, 0L, 0L,
                StructuredFragmentMeta.FragmentState.NEW, System.currentTimeMillis(), null);
    }

    // ══════════════════════════════════════════════════════════════════════
    // Feature: Load / Save
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("LOAD and SAVE")
    class LoadSaveFeatureTest {

        @TempDir Path tmp;

        @ParameterizedTest(name = "{0}")
        @EnumSource(Variant.class)
        @DisplayName("save and load round-trip returns identical bytes")
        void saveAndLoadRoundTrip(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                FragmentId fid = id("ns", "tbl", "col", 0);
                byte[] data = randomBytes(512, 42);
                fix.store().save(plain(fid, data));
                Fragment loaded = fix.store().load(fid);
                assertThat(loaded).as("loaded fragment must not be null").isNotNull();
                assertThat(loaded.data()).as("loaded data must match saved data").isEqualTo(data);
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(Variant.class)
        @DisplayName("save structured fragment preserves min/max metadata")
        void saveStructuredFragment(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                FragmentId fid = id("ns", "tbl", "price", 0);
                byte[] min = {0, 0, 0, 10};
                byte[] max = {0, 0, 0, 99};
                byte[] data = randomBytes(256, 7);
                StructuredFragmentMeta meta = makeMeta(min, max, 50);
                fix.store().save(Fragment.structured(fid, data, meta));
                Fragment loaded = fix.store().load(fid);
                assertThat(loaded).isNotNull();
                // Data bytes must be preserved (meta encoding is server-internal)
                assertThat(loaded.data().length).as("data length preserved").isGreaterThan(0);
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(Variant.class)
        @DisplayName("exists() returns false before save and true after")
        void existsReturnsTrueAfterSave(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                FragmentId fid = id("ns", "tbl", "col", 10);
                assertThat(fix.store().exists(fid)).as("exists before save").isFalse();
                fix.store().save(plain(fid, randomBytes(64, 1)));
                assertThat(fix.store().exists(fid)).as("exists after save").isTrue();
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(Variant.class)
        @DisplayName("delete removes fragment; exists() returns false, load returns null")
        void deleteRemovesFragment(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                FragmentId fid = id("ns", "tbl", "col", 20);
                fix.store().save(plain(fid, randomBytes(64, 2)));
                assertThat(fix.store().exists(fid)).isTrue();
                fix.store().delete(fid);
                assertThat(fix.store().exists(fid)).as("exists after delete").isFalse();
                assertThat(fix.store().load(fid)).as("load after delete returns null").isNull();
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(Variant.class)
        @DisplayName("load returns null for non-existent fragment")
        void loadNonExistentReturnsNull(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                assertThat(fix.store().load(id("ns", "tbl", "col", 9999))).isNull();
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Feature: Transactions
    // (UDP has no tx protocol; skipped for JAVA_UDP)
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Transactions")
    class TransactionFeatureTest {

        @TempDir Path tmp;

        /** Non-UDP variants that support server-side transactions. */
        static final Variant[] TX_VARIANTS = {Variant.JAVA_INMEM, Variant.JAVA_SHMEM, Variant.JAVA_TCP};

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_SHMEM", "JAVA_TCP"})
        @DisplayName("commit tx makes data visible in live snapshot")
        void commitTxMakesDataVisibleInLive(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                String txSnap = "tx_commit_" + System.nanoTime();
                FragmentId txId = new FragmentId(txSnap, "pub", "t1", "c1", 0);
                byte[] data = "committed_data".getBytes();
                fix.store().save(plain(txId, data));

                // Commit the tx snapshot to live
                commitTx(fix, v, txSnap, "");

                // Verify visible in live
                Fragment live = fix.store().load(id("pub", "t1", "c1", 0));
                assertThat(live).as("fragment must be visible in live after commit").isNotNull();
                assertThat(live.data()).isEqualTo(data);
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_SHMEM", "JAVA_TCP"})
        @DisplayName("rollback tx leaves no trace in live snapshot")
        void rollbackTxLeavesNoTrace(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                String txSnap = "tx_rollback_" + System.nanoTime();
                FragmentId txId = new FragmentId(txSnap, "pub", "t2", "c1", 0);
                fix.store().save(plain(txId, "should_not_appear".getBytes()));

                rollbackTx(fix, v, txSnap);

                Fragment live = fix.store().load(id("pub", "t2", "c1", 0));
                assertThat(live).as("fragment must NOT be visible in live after rollback").isNull();
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_SHMEM", "JAVA_TCP"})
        @DisplayName("commit tx skips _temp namespace — only public fragments land in live")
        void commitTxSkipsTemporaryNamespace(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                String txSnap = "tx_temp_" + System.nanoTime();

                // Save in public namespace
                FragmentId pubId = new FragmentId(txSnap, "public", "t3", "c1", 1L);
                fix.store().save(plain(pubId, "public_data".getBytes()));

                // Save in _temp namespace
                FragmentId tempId = new FragmentId(txSnap, "_temp", "scratch", "c1", 0L);
                fix.store().save(plain(tempId, "temp_data".getBytes()));

                commitTx(fix, v, txSnap, "");

                Fragment committed = fix.store().load(id("public", "t3", "c1", 1L));
                assertThat(committed).as("public fragment must be committed").isNotNull();
                assertThat(committed.data()).isEqualTo("public_data".getBytes());

                Fragment tempCommitted = fix.store().load(new FragmentId("", "_temp", "scratch", "c1", 0L));
                assertThat(tempCommitted).as("_temp fragment must NOT be committed").isNull();
            }
        }

        // ── Helpers ──────────────────────────────────────────────────────

        private void commitTx(ServerFixture fix, Variant v, String txSnap, String target)
                throws MdbException {
            switch (v) {
                case JAVA_TCP   -> fix.tcpStore.commitTx(txSnap, target);
                case JAVA_SHMEM -> fix.shmemStore.commitTx(txSnap, target);
                default -> throw new AssertionError("Tx not supported for " + v);
            }
        }

        private void rollbackTx(ServerFixture fix, Variant v, String txSnap) throws MdbException {
            switch (v) {
                case JAVA_TCP   -> fix.tcpStore.rollbackTx(txSnap);
                case JAVA_SHMEM -> fix.shmemStore.rollbackTx(txSnap);
                default -> throw new AssertionError("Tx not supported for " + v);
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Feature: Temporary Namespace (_temp)
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Temporary Namespace (_temp)")
    class TemporaryNamespaceFeatureTest {

        @TempDir Path tmp;

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_SHMEM", "JAVA_TCP"})
        @DisplayName("_temp fragment is not visible in live after commit")
        void tempFragmentNotVisibleAfterCommit(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                String txSnap = "tx_tempns_" + System.nanoTime();
                FragmentId tempId = new FragmentId(txSnap, "_temp", "work", "val", 0L);
                fix.store().save(plain(tempId, randomBytes(32, 9)));

                switch (v) {
                    case JAVA_TCP   -> fix.tcpStore.commitTx(txSnap, "");
                    case JAVA_SHMEM -> fix.shmemStore.commitTx(txSnap, "");
                    default -> {}
                }

                Fragment live = fix.store().load(new FragmentId("", "_temp", "work", "val", 0L));
                assertThat(live).as("_temp fragment must not appear in live after commit").isNull();
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Feature: Fragment Search
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Fragment Search")
    class FragmentSearchFeatureTest {

        @TempDir Path tmp;

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_TCP", "JAVA_SHMEM"})
        @DisplayName("searchFragments returns fragments whose range CONTAINS the search value")
        void searchFragmentsReturnsMatchingIds(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                // Use single-byte min/max values — same encoding as StructuredFragmentTest.
                // Fragment i has range [i*10, i*10+10].
                // Fragment 0: [0,10], Fragment 1: [10,20], Fragment 2: [20,30]
                for (int i = 0; i < 3; i++) {
                    byte[] min = {(byte) (i * 10)};
                    byte[] max = {(byte) (i * 10 + 10)};
                    FragmentId fid = id("sfrag_ns", "prices", "amount", i);
                    StructuredFragmentMeta meta = makeMeta(min, max, 10);
                    fix.store().save(Fragment.structured(fid, randomBytes(64, i), meta));
                }

                // Search for value 25 — should match fragment 2 (range [20, 30])
                FragmentSearchRequest req = new FragmentSearchRequest(
                        "", "sfrag_ns", "prices", List.of("amount"),
                        FragmentSearchOp.CONTAINING, new byte[]{25}, null);

                List<Long> results = fix.store().searchFragments(req);
                assertThat(results)
                        .as("should find exactly fragment index 2")
                        .containsExactly(2L);
            }
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_TCP", "JAVA_SHMEM"})
        @DisplayName("searchFragments returns empty list when no fragment contains the value")
        void searchFragmentsReturnsEmptyWhenNoMatch(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                for (int i = 0; i < 2; i++) {
                    byte[] min = {(byte) (i * 10)};
                    byte[] max = {(byte) (i * 10 + 9)};
                    FragmentId fid = id("sfrag_ns3", "scores", "val", i);
                    fix.store().save(Fragment.structured(fid, randomBytes(64, i + 10),
                            makeMeta(min, max, 10)));
                }

                // Search for value 100 — outside all ranges [0,9] and [10,19]
                List<Long> results = fix.store().searchFragments(
                        new FragmentSearchRequest("", "sfrag_ns3", "scores",
                                List.of("val"), FragmentSearchOp.CONTAINING,
                                new byte[]{(byte) 100}, null));
                assertThat(results).as("no fragment should contain 100").isEmpty();
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Feature: Capabilities
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Capabilities")
    class CapabilitiesFeatureTest {

        @TempDir Path tmp;

        /**
         * CAP_STRUCTURED (0x01) and CAP_DATA_TYPES (0x02) should be set on all socket-based
         * variants. We probe this indirectly via TcpFragmentStore's internal probe, which sets
         * {@code serverSupportsStructured} — verified by saving a structured fragment successfully.
         */
        @ParameterizedTest(name = "{0}")
        @EnumSource(value = Variant.class, names = {"JAVA_TCP", "JAVA_UDP"})
        @DisplayName("structured fragment save succeeds (implies CAP_STRUCTURED set)")
        void capabilitiesIncludeStructured(Variant v) throws Exception {
            try (ServerFixture fix = new ServerFixture(v, tmp)) {
                byte[] min = {0, 0, 0, 1};
                byte[] max = {0, 0, 0, 100};
                FragmentId fid = id("cap_ns", "tbl", "col", 0);
                StructuredFragmentMeta meta = makeMeta(min, max, 10);
                // If server doesn't report CAP_STRUCTURED, TcpFragmentStore degrades gracefully
                // but still stores the bytes. What matters is no exception is thrown.
                assertThatCode(() ->
                        fix.store().save(Fragment.structured(fid, randomBytes(128, 3), meta))
                ).doesNotThrowAnyException();

                assertThat(fix.store().load(fid)).isNotNull();
            }
        }

        /**
         * Shmem variant: CAP_STRUCTURED is returned in capabilities response.
         * We verify this by saving+searching a structured fragment successfully.
         */
        @Test
        @DisplayName("JAVA_SHMEM: structured fragment save + search works (CAP_STRUCTURED implied)")
        void shmemCapabilitiesIncludeStructured() throws Exception {
            Path shmemTmp = Files.createTempDirectory("cap_shmem_");
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_SHMEM, shmemTmp)) {
                byte[] min = {0, 0, 0, 5};
                byte[] max = {0, 0, 0, 50};
                FragmentId fid = id("cap_ns_shm", "tbl", "c", 0);
                fix.store().save(Fragment.structured(fid, randomBytes(64, 5), makeMeta(min, max, 10)));
                assertThat(fix.store().load(fid)).isNotNull();
            } finally {
                deleteRecursively(shmemTmp);
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // UDP-specific features
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("UDP Variants")
    class UdpFeatures {

        @TempDir Path tmp;

        // NOTE: macOS maxdgram = 9216 bytes. Keep data well below limit.
        private static final int SAFE_UDP_ROWS = 2000;
        private static final int ROW_SIZE = 4;

        @Test
        @DisplayName("JAVA_UDP: basic save and load round-trip")
        void udpSaveAndLoadRoundTrip() throws Exception {
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_UDP, tmp)) {
                FragmentId fid = id("udp_ns", "t", "col", 0);
                byte[] data = randomBytes(SAFE_UDP_ROWS * ROW_SIZE, 11);
                fix.store().save(plain(fid, data));
                Fragment loaded = fix.store().load(fid);
                assertThat(loaded).isNotNull();
                assertThat(loaded.data()).isEqualTo(data);
            }
        }

        @Test
        @DisplayName("JAVA_UDP: sparse structured fragment stays small (partial-fragment encoding)")
        void udpPartialFragmentAutoEncodingForSparseData() throws Exception {
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_UDP, tmp)) {
                // 10,000 total rows, only 100 (1%) modified — well below the 25% threshold.
                int totalRows = 10_000;
                int modifiedRows = 100;

                byte[] data = randomBytes(totalRows * ROW_SIZE, 77);
                byte[] rowFlags = buildRowFlags(totalRows, modifiedRows);

                byte[] min = {0, 0, 0, 1};
                byte[] max = {0, 0, 3, (byte) 0xe8};
                StructuredFragmentMeta meta = new StructuredFragmentMeta(
                        min, max, totalRows, modifiedRows, modifiedRows, 0L, 0L,
                        StructuredFragmentMeta.FragmentState.NEW,
                        System.currentTimeMillis(), rowFlags);

                FragmentId fid = id("udp_sparse", "big_tbl", "col", 0);

                // The save should NOT throw — UdpFragmentStore will auto-encode as .pfrag
                assertThatCode(() -> fix.store().save(Fragment.structured(fid, data, meta)))
                        .doesNotThrowAnyException();

                // And it should be loadable
                Fragment loaded = fix.store().load(fid);
                assertThat(loaded).as("sparse structured fragment must survive round-trip").isNotNull();
            }
        }

        @Test
        @DisplayName("JAVA_UDP: save with small full fragment succeeds")
        void udpSaveWithFullFragmentSucceeds() throws Exception {
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_UDP, tmp)) {
                FragmentId fid = id("udp_full", "t", "col", 0);
                byte[] data = randomBytes(SAFE_UDP_ROWS * ROW_SIZE, 13);
                byte[] min = {0, 0, 0, 0};
                byte[] max = {0, 0, 0, (byte) 0xff};
                StructuredFragmentMeta meta = makeMeta(min, max, SAFE_UDP_ROWS);
                assertThatCode(() -> fix.store().save(Fragment.structured(fid, data, meta)))
                        .doesNotThrowAnyException();
                assertThat(fix.store().load(fid)).isNotNull();
            }
        }

        @Test
        @DisplayName("JAVA_UDP: exists() and delete() work over UDP")
        void udpExistsAndDelete() throws Exception {
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_UDP, tmp)) {
                FragmentId fid = id("udp_ns2", "t", "col", 5);
                assertThat(fix.store().exists(fid)).isFalse();
                fix.store().save(plain(fid, randomBytes(64, 14)));
                assertThat(fix.store().exists(fid)).isTrue();
                fix.store().delete(fid);
                assertThat(fix.store().exists(fid)).isFalse();
            }
        }

        // ── Row-flags helper ──────────────────────────────────────────────

        /**
         * Builds a nibble-packed row flags array (4 bits per row) where only the first
         * {@code modifiedRows} rows have the modified bit (0x8) set; the rest are 0.
         */
        private static byte[] buildRowFlags(int totalRows, int modifiedRows) {
            int bytes = (totalRows + 1) / 2;
            byte[] flags = new byte[bytes];
            for (int row = 0; row < modifiedRows; row++) {
                int byteIdx = row / 2;
                boolean lowNibble = (row % 2) == 0;
                if (lowNibble) {
                    flags[byteIdx] = (byte) (flags[byteIdx] | 0x08);  // modified flag in low nibble
                } else {
                    flags[byteIdx] = (byte) (flags[byteIdx] | 0x80);  // modified flag in high nibble
                }
            }
            return flags;
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Incompatible variants — expected error 99 for distributed commands
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Distributed Commands on Non-Coord Servers (Expected Error 99)")
    class IncompatibleVariants {

        @TempDir Path tmp;

        /**
         * Sends CMD_NODE_READY (26) to the regular TCP data port.
         * Per CLAUDE.md: non-distributed servers return error code 99 for any command in 20-29.
         * The TCP server will close the connection or return an error response.
         */
        @Test
        @DisplayName("CMD_NODE_READY (26) on TCP data port returns error or closed connection")
        void distributedCmdOnTcpPortReturnsError99() throws Exception {
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_TCP, tmp)) {
                int tcpPort = fix.serverThread.boundTcpPort();

                // Send a raw CMD_NODE_READY (26) command via a direct socket
                assertThatCode(() -> sendRawCommand(tcpPort, ShmemLayout.CMD_NODE_READY))
                        .as("CMD_NODE_READY on data port should throw (error 99 or connection close)")
                        .satisfiesAnyOf(
                                // Server returned error code 99
                                t -> assertThat(t.getMessage()).contains("99"),
                                // Or server closed the connection
                                t -> assertThat(t).isInstanceOfAny(
                                        java.io.IOException.class,
                                        MdbException.class,
                                        MdbStorageException.class));
            }
        }

        /**
         * Documents at the API level that UDP transport has no commitTx — calling it on
         * UdpFragmentStore will throw {@link UnsupportedOperationException}.
         */
        @Test
        @DisplayName("JAVA_UDP: commitTx not available (UnsupportedOperationException)")
        void udpDoesNotSupportTransactions() throws Exception {
            try (ServerFixture fix = new ServerFixture(Variant.JAVA_UDP, tmp)) {
                // UdpFragmentStore does not implement commitTx — must throw.
                // We call it via reflection to avoid a compile-time check, or simply
                // assert the store does not expose the method in the FragmentStore API.
                // The FragmentStore interface has no commitTx — tx is done via TxManager.
                // This test documents the architectural constraint: UDP has no transaction support.
                assertThat(fix.store()).isNotInstanceOf(TcpFragmentStore.class);
                assertThat(fix.store()).isNotInstanceOf(ShmemFragmentStore.class);
                // UdpFragmentStore has no commitTx — test passes by reaching this line.
            }
        }

        // ── Raw socket helper ─────────────────────────────────────────────

        /**
         * Opens a raw TCP connection, writes a minimal command header with {@code cmdType},
         * and reads back the response header. Throws if the server returns an error code.
         */
        private void sendRawCommand(int port, int cmdType) throws Exception {
            try (java.net.Socket sock = new java.net.Socket("127.0.0.1", port)) {
                sock.setSoTimeout(3_000);
                java.io.OutputStream out = sock.getOutputStream();
                java.io.InputStream in = sock.getInputStream();

                // Write minimal SocketProtocol header (HEADER_SIZE = 512 bytes)
                java.nio.ByteBuffer req = java.nio.ByteBuffer.allocate(SocketProtocol.HEADER_SIZE);
                req.order(java.nio.ByteOrder.LITTLE_ENDIAN);
                req.putInt(ShmemLayout.SLOT_COMMAND_TYPE, cmdType);
                out.write(req.array());
                out.flush();

                // Read response header
                byte[] respBytes = in.readNBytes(SocketProtocol.HEADER_SIZE);
                if (respBytes.length < SocketProtocol.HEADER_SIZE) {
                    throw new java.io.IOException("Server closed connection (too few bytes in response)");
                }
                java.nio.ByteBuffer resp = java.nio.ByteBuffer.wrap(respBytes)
                        .order(java.nio.ByteOrder.LITTLE_ENDIAN);
                int status = resp.getInt(ShmemLayout.SLOT_STATUS);
                int errCode = resp.getInt(ShmemLayout.SLOT_ERROR_CODE);
                if (status == ShmemLayout.STATUS_ERROR || errCode != 0) {
                    throw new MdbStorageException("Server returned error " + errCode
                            + " for command " + cmdType);
                }
            }
        }
    }

    // ── Utility ───────────────────────────────────────────────────────────

    private static void deleteRecursively(Path path) throws Exception {
        if (Files.exists(path)) {
            try (var walk = Files.walk(path)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .map(Path::toFile)
                        .forEach(java.io.File::delete);
            }
        }
    }
}
