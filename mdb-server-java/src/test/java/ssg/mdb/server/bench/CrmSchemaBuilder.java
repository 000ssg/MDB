package ssg.mdb.server.bench;

import ssg.mdb.api.*;

import java.util.List;

/**
 * Builds the 8-table CRM schema and registers it in a given TableDescriptorStore.
 *
 * <p>All tables live in the {@code crm} namespace.
 */
public final class CrmSchemaBuilder {

    public static final String NS = "crm";

    private CrmSchemaBuilder() {}

    /** Register all 8 CRM tables into {@code store} under {@code snapshot}. */
    public static void createSchema(TableDescriptorStore store, String snapshot) throws MdbException {
        store.save(snapshot, organizations());
        store.save(snapshot, contacts());
        store.save(snapshot, deals());
        store.save(snapshot, activities());
        store.save(snapshot, products());
        store.save(snapshot, lineItems());
        store.save(snapshot, invoices());
        store.save(snapshot, invoiceLines());
    }

    public static TableDescriptor organizations() {
        return new TableDescriptor(NS, "organizations", List.of(
            ColumnDescriptor.builder("id",         ColumnType.LONG  ).nullable(false).build(),
            ColumnDescriptor.builder("name",       ColumnType.TEXT  ).nullable(false).maxLength(200)
                .compositeUnique(true).build(),
            ColumnDescriptor.builder("industry",   ColumnType.TEXT  ).nullable(true) .maxLength(100)
                .compositeUnique(true).build(),
            ColumnDescriptor.builder("revenue",    ColumnType.DOUBLE).nullable(true) .minValue(0).build(),
            ColumnDescriptor.builder("parent_org", ColumnType.REFERENCE).nullable(true)
                .referencedTable(NS, "organizations").rowBits(20).build()
        ));
    }

    public static TableDescriptor contacts() {
        return new TableDescriptor(NS, "contacts", List.of(
            ColumnDescriptor.builder("id",         ColumnType.LONG     ).nullable(false).build(),
            ColumnDescriptor.builder("org_id",     ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "organizations").rowBits(20).build(),
            ColumnDescriptor.builder("first_name", ColumnType.TEXT).nullable(false).maxLength(100).build(),
            ColumnDescriptor.builder("last_name",  ColumnType.TEXT).nullable(false).maxLength(100)
                .indexed(true).build(),
            ColumnDescriptor.builder("email",      ColumnType.TEXT).nullable(true) .maxLength(255)
                .unique(true).build(),
            ColumnDescriptor.builder("phone",      ColumnType.TEXT).nullable(true) .maxLength(50) .build()
        ));
    }

    public static TableDescriptor deals() {
        return new TableDescriptor(NS, "deals", List.of(
            ColumnDescriptor.builder("id",          ColumnType.LONG     ).nullable(false).build(),
            ColumnDescriptor.builder("contact_id",  ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "contacts").rowBits(20).build(),
            ColumnDescriptor.builder("org_id",      ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "organizations").rowBits(20).build(),
            ColumnDescriptor.builder("title",       ColumnType.TEXT  ).nullable(false).maxLength(300).build(),
            ColumnDescriptor.builder("amount",      ColumnType.DOUBLE).nullable(true) .minValue(0).build(),
            ColumnDescriptor.builder("status",      ColumnType.TEXT  ).nullable(false).maxLength(50).build()
        ));
    }

    public static TableDescriptor activities() {
        return new TableDescriptor(NS, "activities", List.of(
            ColumnDescriptor.builder("id",          ColumnType.LONG     ).nullable(false).build(),
            ColumnDescriptor.builder("contact_id",  ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "contacts").rowBits(20).build(),
            ColumnDescriptor.builder("deal_id",     ColumnType.REFERENCE).nullable(true)
                .referencedTable(NS, "deals").rowBits(20).build(),
            ColumnDescriptor.builder("type",        ColumnType.TEXT ).nullable(false).maxLength(50).build(),
            ColumnDescriptor.builder("notes",       ColumnType.TEXT ).nullable(true) .maxLength(1000).build(),
            ColumnDescriptor.builder("occurred_ms", ColumnType.LONG ).nullable(false).build()
        ));
    }

    public static TableDescriptor products() {
        return new TableDescriptor(NS, "products", List.of(
            ColumnDescriptor.builder("id",          ColumnType.LONG  ).nullable(false).build(),
            ColumnDescriptor.builder("name",        ColumnType.TEXT  ).nullable(false).maxLength(200).build(),
            ColumnDescriptor.builder("sku",         ColumnType.TEXT  ).nullable(true) .maxLength(100).build(),
            ColumnDescriptor.builder("unit_price",  ColumnType.DOUBLE).nullable(false).minValue(0).build(),
            ColumnDescriptor.builder("category",    ColumnType.TEXT  ).nullable(true) .maxLength(100).build()
        ));
    }

    public static TableDescriptor lineItems() {
        return new TableDescriptor(NS, "line_items", List.of(
            ColumnDescriptor.builder("id",          ColumnType.LONG     ).nullable(false).build(),
            ColumnDescriptor.builder("deal_id",     ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "deals").rowBits(20).build(),
            ColumnDescriptor.builder("product_id",  ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "products").rowBits(20).build(),
            ColumnDescriptor.builder("quantity",    ColumnType.INT   ).nullable(false).minValue(1).build(),
            ColumnDescriptor.builder("unit_price",  ColumnType.DOUBLE).nullable(false).minValue(0).build(),
            ColumnDescriptor.builder("discount_pct",ColumnType.DOUBLE).nullable(true) .minValue(0).maxValue(100).build()
        ));
    }

    public static TableDescriptor invoices() {
        return new TableDescriptor(NS, "invoices", List.of(
            ColumnDescriptor.builder("id",          ColumnType.LONG     ).nullable(false).build(),
            ColumnDescriptor.builder("deal_id",     ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "deals").rowBits(20).build(),
            ColumnDescriptor.builder("issued_ms",   ColumnType.LONG ).nullable(false).build(),
            ColumnDescriptor.builder("due_ms",      ColumnType.LONG ).nullable(true).build(),
            ColumnDescriptor.builder("total_amount",ColumnType.DOUBLE).nullable(false).minValue(0).build(),
            ColumnDescriptor.builder("paid",        ColumnType.BOOLEAN).nullable(false).build()
        ));
    }

    public static TableDescriptor invoiceLines() {
        return new TableDescriptor(NS, "invoice_lines", List.of(
            ColumnDescriptor.builder("id",          ColumnType.LONG     ).nullable(false).build(),
            ColumnDescriptor.builder("invoice_id",  ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "invoices").rowBits(20).cascadeDelete(true).build(),
            ColumnDescriptor.builder("product_id",  ColumnType.REFERENCE).nullable(false)
                .referencedTable(NS, "products").rowBits(20).cascadeDelete(true).build(),
            ColumnDescriptor.builder("quantity",    ColumnType.INT   ).nullable(false).minValue(1).build(),
            ColumnDescriptor.builder("line_total",  ColumnType.DOUBLE).nullable(false).minValue(0).build()
        ));
    }
}
