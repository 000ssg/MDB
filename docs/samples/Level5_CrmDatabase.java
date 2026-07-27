import ssg.mdb.api.*;
import ssg.mdb.ipc.*;
import ssg.mdb.server.*;
import ssg.mdb.server.bench.*;   // CrmDataGenerator, CrmSchemaBuilder (from test jar)
import ssg.mdb.shmem.ShmemLayout;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Level 5 — Full CRM database scenario.
 *
 * Demonstrates:
 *  - Build an 8-table CRM schema using CrmSchemaBuilder
 *  - Generate SMALL dataset with CrmDataGenerator
 *  - Save all fragments (organizations, contacts, deals, products)
 *  - Run concurrent updates from 2 writer threads
 *  - Query contacts by fragment range using structured search
 *  - Print a summary: org count, contact count, deal count
 *
 * NOTE: This sample depends on classes from the mdb-server-java *test* jar
 * (CrmDataGenerator and CrmSchemaBuilder). Use the test-jar when compiling:
 *
 *   CP_TEST=mdb-server-java/target/mdb-server-java-*-tests.jar
 *   javac -cp $CP:$CP_TEST docs/samples/Level5_CrmDatabase.java -d /tmp/mdb_samples
 *   java  -cp $CP:$CP_TEST:/tmp/mdb_samples Level5_CrmDatabase
 */
public class Level5_CrmDatabase {

    public static void main(String[] args) throws Exception {
        Path tmpDir = Files.createTempDirectory("mdb_level5_");
        String shmemPath = tmpDir.resolve("shmem").toString();
        String basePath  = tmpDir.resolve("data").toString();
        Files.createDirectories(Path.of(basePath));

        // ── Start the server ──────────────────────────────────────────────────
        JavaMdbServer server = JavaMdbServer.builder()
            .shmemPath(shmemPath)
            .basePath(basePath)
            .commandSlots(32)
            .arenaSize(64L * 1024 * 1024)
            .compressionMode(CompressionMode.SERVER_SIDE)
            .workerThreads(4)
            .build();
        server.start();

        long rdy = System.currentTimeMillis() + 5_000;
        while (!Files.exists(Path.of(shmemPath)) && System.currentTimeMillis() < rdy) Thread.sleep(10);

        long shmemSize = ShmemLayout.HEADER_SIZE + 32L * ShmemLayout.SLOT_SIZE + 64L * 1024 * 1024;
        ShmemChannel channel = new ShmemChannel(shmemPath, shmemSize);
        MdbConfig cfg = MdbConfig.defaults(basePath).withCommandSlots(32);
        ShmemFragmentStore store = new ShmemFragmentStore(channel, cfg);

        // ── Build 8-table CRM schema ──────────────────────────────────────────
        FileFragmentStore fileStore = new FileFragmentStore(Path.of(basePath));
        CrmSchemaBuilder schema = new CrmSchemaBuilder();
        schema.buildAll(fileStore.tableDescriptorStore());
        System.out.println("CRM schema written for " + CrmSchemaBuilder.NS + " namespace.");

        // ── Generate and save SMALL dataset ──────────────────────────────────
        CrmDataGenerator gen = new CrmDataGenerator(42L, CrmDataGenerator.DataSize.SMALL);
        List<Fragment> orgs     = gen.generateOrganizations();
        List<Fragment> contacts = gen.generateContacts(CrmDataGenerator.DataSize.SMALL.orgs);
        List<Fragment> deals    = gen.generateDeals(
            CrmDataGenerator.DataSize.SMALL.contacts,
            CrmDataGenerator.DataSize.SMALL.orgs);
        List<Fragment> products = gen.generateProducts();

        long totalFragments = 0;
        long totalBytes     = 0;
        for (Fragment f : orgs)     { store.save(f); totalFragments++; totalBytes += f.data().length; }
        for (Fragment f : contacts) { store.save(f); totalFragments++; totalBytes += f.data().length; }
        for (Fragment f : deals)    { store.save(f); totalFragments++; totalBytes += f.data().length; }
        for (Fragment f : products) { store.save(f); totalFragments++; totalBytes += f.data().length; }

        System.out.printf("Loaded %d fragments, %.1f KB total%n", totalFragments, totalBytes / 1024.0);
        System.out.printf("  Organizations: %d rows  (SMALL)%n", CrmDataGenerator.DataSize.SMALL.orgs);
        System.out.printf("  Contacts:      %d rows%n", CrmDataGenerator.DataSize.SMALL.contacts);
        System.out.printf("  Deals:         %d rows%n", CrmDataGenerator.DataSize.SMALL.deals);

        // ── Concurrent updates from 2 writer threads ──────────────────────────
        // Each writer alternates between inserting new contacts and updating deal status.
        int writerCount = 2;
        long durationMs = 3_000; // 3 s demonstration run
        AtomicLong ops = new AtomicLong(0);

        ExecutorService pool = Executors.newFixedThreadPool(writerCount);
        List<Future<?>> futures = new ArrayList<>();
        long deadline = System.currentTimeMillis() + durationMs;

        for (int w = 0; w < writerCount; w++) {
            final int wid = w;
            futures.add(pool.submit(() -> {
                Random rng = new Random(wid * 7919L);
                String[] statuses = {"OPEN", "WON", "LOST", "IN_PROGRESS"};
                long seqId = 500_000L + wid * 100_000L;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        if (rng.nextBoolean()) {
                            // Insert a new contact id fragment
                            seqId++;
                            byte[] data = buildLong(seqId);
                            FragmentId fid = new FragmentId("_live", CrmSchemaBuilder.NS, "contacts", "id", seqId);
                            store.save(Fragment.uncompressed(fid, data));
                        } else {
                            // Update deal status
                            String status = statuses[rng.nextInt(statuses.length)];
                            byte[] data = buildText(status);
                            FragmentId fid = new FragmentId("_live", CrmSchemaBuilder.NS, "deals", "status", 1L);
                            store.save(Fragment.uncompressed(fid, data));
                        }
                        ops.incrementAndGet();
                    } catch (Exception e) {
                        // count as noise
                    }
                }
                return null;
            }));
        }

        for (Future<?> f : futures) f.get();
        pool.shutdown();

        System.out.printf("Concurrent writers ran %d ops in %d s (%,.0f ops/sec)%n",
            ops.get(), durationMs / 1000, ops.get() * 1000.0 / durationMs);

        // ── Query contacts via structured fragment search ──────────────────────
        // (Only works if contacts were saved as structured fragments with metadata)
        // Here we demonstrate the API; results depend on whether the data generator
        // emits structured fragments (it currently emits structured for shmem mode).
        try {
            FragmentSearchRequest req = new FragmentSearchRequest(
                "_live", CrmSchemaBuilder.NS, "contacts",
                List.of("id"), FragmentSearchOp.IN_RANGE,
                encodeLong(1L), encodeLong(1000L));
            List<Long> matchingFragments = store.searchFragments(req);
            System.out.println("Contact id fragments in range [1, 1000]: " + matchingFragments.size());
        } catch (Exception e) {
            System.out.println("Structured search not available (server: " + e.getMessage() + ")");
        }

        // ── Cleanup ───────────────────────────────────────────────────────────
        store.close();
        channel.close();
        server.close();
        System.out.println("Done.");
    }

    private static byte[] buildLong(long value) {
        byte[] data = new byte[9];
        data[0] = 2;
        long enc = value ^ Long.MIN_VALUE;
        for (int i = 0; i < 8; i++) data[1 + i] = (byte)(enc >>> (56 - i * 8));
        return data;
    }

    private static byte[] buildText(String value) {
        byte[] utf8 = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(4 + 4 + 1 + 4 + utf8.length)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(1); buf.putInt(0); buf.put((byte) 2); buf.putInt(utf8.length); buf.put(utf8);
        return buf.array();
    }

    private static byte[] encodeLong(long value) {
        long enc = value ^ Long.MIN_VALUE;
        byte[] bytes = new byte[8];
        for (int i = 0; i < 8; i++) bytes[i] = (byte)(enc >>> (56 - i * 8));
        return bytes;
    }
}
