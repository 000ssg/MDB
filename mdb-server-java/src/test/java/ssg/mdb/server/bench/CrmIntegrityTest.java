package ssg.mdb.server.bench;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;
import ssg.mdb.server.DirectMdbServer;
import ssg.mdb.server.FileFragmentStore;
import ssg.mdb.server.InMemoryFragmentStore;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Functional (always-run) tests for CRM referential integrity via drop/truncate.
 *
 * <p>These tests use the CRM schema from {@link CrmSchemaBuilder} and verify that:
 * <ul>
 *   <li>Dropping {@code organizations} is blocked because {@code contacts.org_id} has
 *       {@code cascadeDelete=false}.
 *   <li>Truncating {@code invoice_lines} (no inbound non-cascade refs) succeeds.
 *   <li>Truncating {@code invoices} after clearing {@code invoice_lines} succeeds.
 * </ul>
 *
 * <p>These tests always run (no {@code @EnabledIfSystemProperty}).
 */
class CrmIntegrityTest {

    @TempDir
    Path tmp;

    FileFragmentStore store;

    @BeforeEach
    void setup() throws Exception {
        store = new FileFragmentStore(tmp);
        CrmSchemaBuilder.createSchema(store.tableDescriptorStore(), "_live");

        // Seed minimal SMALL CRM data
        CrmDataGenerator gen = new CrmDataGenerator(42L, CrmDataGenerator.DataSize.SMALL);
        for (Fragment f : gen.generateOrganizations())   store.save(f);
        for (Fragment f : gen.generateContacts(CrmDataGenerator.DataSize.SMALL.orgs)) store.save(f);
        for (Fragment f : gen.generateInvoices(CrmDataGenerator.DataSize.SMALL.deals)) store.save(f);
        for (Fragment f : gen.generateInvoiceLines(
                CrmDataGenerator.DataSize.SMALL.deals,
                CrmDataGenerator.DataSize.SMALL.deals)) store.save(f);
    }

    /**
     * Drop {@code organizations} table → blocked because {@code contacts.org_id}
     * has {@code cascadeDelete=false}.
     * Truncate {@code invoice_lines} → succeeds (no non-cascade inbound refs).
     * Truncate {@code invoices} → succeeds (no non-cascade inbound refs once invoice_lines gone).
     */
    @Test
    void testDropIntegrityViolation() throws Exception {
        // 1. Drop organizations must throw because contacts.org_id is cascadeDelete=false
        assertThrows(ReferentialIntegrityException.class,
            () -> store.drop(DropRequest.dropTable("_live", CrmSchemaBuilder.NS, "organizations")),
            "Dropping organizations should be blocked by contacts.org_id (cascadeDelete=false)");

        // 2. Truncate invoice_lines — should succeed (cascadeDelete=true on invoice_id and
        //    product_id, so they are weak-entity refs; no non-cascade table points to invoice_lines)
        assertDoesNotThrow(
            () -> store.drop(DropRequest.truncate("_live", CrmSchemaBuilder.NS, "invoice_lines")),
            "Truncating invoice_lines should succeed");

        // Verify invoice_lines fragments are gone
        assertFalse(store.exists(new FragmentId("_live", CrmSchemaBuilder.NS, "invoice_lines", "id", 1L)),
            "invoice_lines fragments should be deleted after truncate");

        // 3. Truncate invoices — should succeed (invoice_lines already cleared)
        assertDoesNotThrow(
            () -> store.drop(DropRequest.truncate("_live", CrmSchemaBuilder.NS, "invoices")),
            "Truncating invoices should succeed after invoice_lines are cleared");

        // Schema for invoices should still exist (truncate leaves schema)
        TableDescriptor td = store.tableDescriptorStore().load("_live", CrmSchemaBuilder.NS, "invoices");
        assertNotNull(td, "Schema should remain after truncate");
    }

    /**
     * Same integrity test using {@link InMemoryFragmentStore} — zero-IPC variant.
     *
     * <p>Verifies that the in-memory store enforces the same referential integrity
     * rules as the file-backed store.
     */
    @Test
    void testDropIntegrityViolation_inMemory() throws Exception {
        InMemoryFragmentStore inMemStore = new InMemoryFragmentStore();
        CrmSchemaBuilder.createSchema(inMemStore.tableDescriptorStore(), "_live");

        CrmDataGenerator gen = new CrmDataGenerator(42L, CrmDataGenerator.DataSize.SMALL);
        for (Fragment f : gen.generateOrganizations())   inMemStore.save(f);
        for (Fragment f : gen.generateContacts(CrmDataGenerator.DataSize.SMALL.orgs)) inMemStore.save(f);
        for (Fragment f : gen.generateInvoices(CrmDataGenerator.DataSize.SMALL.deals)) inMemStore.save(f);
        for (Fragment f : gen.generateInvoiceLines(
                CrmDataGenerator.DataSize.SMALL.deals,
                CrmDataGenerator.DataSize.SMALL.deals)) inMemStore.save(f);

        // 1. Drop organizations must throw (contacts.org_id cascadeDelete=false)
        assertThrows(ReferentialIntegrityException.class,
            () -> inMemStore.drop(DropRequest.dropTable("_live", CrmSchemaBuilder.NS, "organizations")),
            "InMemory: Dropping organizations should be blocked by contacts.org_id");

        // 2. Truncate invoice_lines should succeed
        assertDoesNotThrow(
            () -> inMemStore.drop(DropRequest.truncate("_live", CrmSchemaBuilder.NS, "invoice_lines")),
            "InMemory: Truncating invoice_lines should succeed");

        assertFalse(inMemStore.exists(new FragmentId("_live", CrmSchemaBuilder.NS, "invoice_lines", "id", 1L)),
            "InMemory: invoice_lines fragments should be deleted after truncate");

        // 3. Truncate invoices should succeed
        assertDoesNotThrow(
            () -> inMemStore.drop(DropRequest.truncate("_live", CrmSchemaBuilder.NS, "invoices")),
            "InMemory: Truncating invoices should succeed after invoice_lines cleared");

        // Schema still present (truncate does not drop schema)
        TableDescriptor td = inMemStore.tableDescriptorStore().load("_live", CrmSchemaBuilder.NS, "invoices");
        assertNotNull(td, "InMemory: Schema should remain after truncate");
    }

    /**
     * Same integrity test using {@link DirectMdbServer} — file-backed, zero-IPC variant.
     *
     * <p>Verifies that the direct (file-backed, no IPC) server enforces the same
     * referential integrity rules as the file-backed and in-memory stores.
     */
    @Test
    void testDropIntegrityViolation_direct() throws Exception {
        java.nio.file.Path directBase = tmp.resolve("direct_integrity_" + System.nanoTime());
        java.nio.file.Files.createDirectories(directBase);
        DirectMdbServer directStore = new DirectMdbServer(directBase);
        CrmSchemaBuilder.createSchema(directStore.tableDescriptorStore(), "_live");

        CrmDataGenerator gen = new CrmDataGenerator(42L, CrmDataGenerator.DataSize.SMALL);
        for (Fragment f : gen.generateOrganizations())   directStore.save(f);
        for (Fragment f : gen.generateContacts(CrmDataGenerator.DataSize.SMALL.orgs)) directStore.save(f);
        for (Fragment f : gen.generateInvoices(CrmDataGenerator.DataSize.SMALL.deals)) directStore.save(f);
        for (Fragment f : gen.generateInvoiceLines(
                CrmDataGenerator.DataSize.SMALL.deals,
                CrmDataGenerator.DataSize.SMALL.deals)) directStore.save(f);

        // 1. Drop organizations must throw (contacts.org_id cascadeDelete=false)
        assertThrows(ReferentialIntegrityException.class,
            () -> directStore.drop(DropRequest.dropTable("_live", CrmSchemaBuilder.NS, "organizations")),
            "Direct: Dropping organizations should be blocked by contacts.org_id");

        // 2. Truncate invoice_lines should succeed
        assertDoesNotThrow(
            () -> directStore.drop(DropRequest.truncate("_live", CrmSchemaBuilder.NS, "invoice_lines")),
            "Direct: Truncating invoice_lines should succeed");

        assertFalse(directStore.exists(new FragmentId("_live", CrmSchemaBuilder.NS, "invoice_lines", "id", 1L)),
            "Direct: invoice_lines fragments should be deleted after truncate");

        // 3. Truncate invoices should succeed
        assertDoesNotThrow(
            () -> directStore.drop(DropRequest.truncate("_live", CrmSchemaBuilder.NS, "invoices")),
            "Direct: Truncating invoices should succeed after invoice_lines cleared");

        // Schema still present (truncate does not drop schema)
        TableDescriptor td = directStore.tableDescriptorStore().load("_live", CrmSchemaBuilder.NS, "invoices");
        assertNotNull(td, "Direct: Schema should remain after truncate");

        directStore.close();
    }
}
