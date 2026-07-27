package ssg.mdb.server.bench;

import ssg.mdb.api.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Generates synthetic CRM data for benchmarks.
 *
 * <p>Data sizes:
 * <ul>
 *   <li>SMALL  —   100 organizations,    500 contacts,   200 deals</li>
 *   <li>MEDIUM —  1000 organizations,   5000 contacts,  2000 deals</li>
 *   <li>LARGE  — 10000 organizations,  50000 contacts, 20000 deals</li>
 * </ul>
 */
public final class CrmDataGenerator {

    public enum DataSize {
        SMALL(100, 500, 200),
        MEDIUM(1000, 5000, 2000),
        LARGE(10000, 50000, 20000);

        public final int orgs, contacts, deals;
        DataSize(int orgs, int contacts, int deals) {
            this.orgs = orgs; this.contacts = contacts; this.deals = deals;
        }
    }

    private final Random rng;
    private final DataSize size;

    // Simulated fragment ID counter per table (single fragment per table for benchmark)
    private static final long FRAG_ID = 1L;
    private static final String SNAPSHOT = "_live";

    public CrmDataGenerator(long seed, DataSize size) {
        this.rng = new Random(seed);
        this.size = size;
    }

    // ── Column fragment builders ──────────────────────────────────────────────

    /**
     * Generate all organization column fragments.
     * Returns one Fragment per column: id, name, industry, revenue, parent_org.
     */
    public List<Fragment> generateOrganizations() {
        int n = size.orgs;
        // Data arrays per column
        long[] ids       = new long[n];
        String[] names   = new String[n];
        String[] industries = new String[n];
        double[] revenues = new double[n];
        long[] parentOrgs = new long[n]; // 0 = no parent (null)

        String[] industryList = {"Technology","Finance","Healthcare","Retail","Manufacturing","Education","Media"};
        for (int i = 0; i < n; i++) {
            ids[i]        = i + 1L;
            names[i]      = "Org_" + (i + 1);
            industries[i] = industryList[i % industryList.length];
            revenues[i]   = 10_000.0 + rng.nextDouble() * 10_000_000.0;
            // ~20% have a parent org (self-ref)
            if (i > 0 && rng.nextDouble() < 0.2) {
                int parentIdx = rng.nextInt(i);
                // encode as reference: fragId=1, rowIndex=parentIdx
                ColumnDescriptor desc = CrmSchemaBuilder.organizations().column("parent_org");
                parentOrgs[i] = desc.encodeReference(FRAG_ID, parentIdx);
            }
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("organizations", "id", ids));
        frags.add(buildTextFragment("organizations", "name", names));
        frags.add(buildTextFragment("organizations", "industry", industries));
        frags.add(buildDoubleFragment("organizations", "revenue", revenues, null));
        frags.add(buildRefOrNullFragment("organizations", "parent_org", parentOrgs));
        return frags;
    }

    /**
     * Generate contact column fragments.
     * @param orgCount number of orgs already generated (for reference range)
     */
    public List<Fragment> generateContacts(int orgCount) {
        int n = size.contacts;
        long[] ids = new long[n];
        long[] orgIds = new long[n];
        String[] firstNames = new String[n];
        String[] lastNames  = new String[n];
        String[] emails     = new String[n];
        String[] phones     = new String[n];

        ColumnDescriptor orgRef = CrmSchemaBuilder.contacts().column("org_id");
        for (int i = 0; i < n; i++) {
            ids[i]        = i + 1L;
            int orgRow    = rng.nextInt(orgCount);
            orgIds[i]     = orgRef.encodeReference(FRAG_ID, orgRow);
            firstNames[i] = "First" + (i + 1);
            lastNames[i]  = "Last" + (i + 1);
            emails[i]     = "contact" + (i + 1) + "@example.com";
            phones[i]     = "+1-555-" + String.format("%07d", i + 1);
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("contacts", "id", ids));
        frags.add(buildRefFragment("contacts", "org_id", orgIds));
        frags.add(buildTextFragment("contacts", "first_name", firstNames));
        frags.add(buildTextFragment("contacts", "last_name", lastNames));
        frags.add(buildTextFragment("contacts", "email", emails));
        frags.add(buildTextFragment("contacts", "phone", phones));
        return frags;
    }

    /**
     * Generate deal column fragments.
     */
    public List<Fragment> generateDeals(int contactCount, int orgCount) {
        int n = size.deals;
        long[] ids       = new long[n];
        long[] contactIds = new long[n];
        long[] orgIds    = new long[n];
        String[] titles  = new String[n];
        double[] amounts = new double[n];
        String[] statuses = new String[n];

        ColumnDescriptor cRef = CrmSchemaBuilder.deals().column("contact_id");
        ColumnDescriptor oRef = CrmSchemaBuilder.deals().column("org_id");
        String[] statusList = {"OPEN","WON","LOST","IN_PROGRESS","CLOSED"};

        for (int i = 0; i < n; i++) {
            ids[i]        = i + 1L;
            contactIds[i] = cRef.encodeReference(FRAG_ID, rng.nextInt(contactCount));
            orgIds[i]     = oRef.encodeReference(FRAG_ID, rng.nextInt(orgCount));
            titles[i]     = "Deal_" + (i + 1) + "_" + randomWord(6);
            amounts[i]    = 500.0 + rng.nextDouble() * 500_000.0;
            statuses[i]   = statusList[rng.nextInt(statusList.length)];
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("deals", "id", ids));
        frags.add(buildRefFragment("deals", "contact_id", contactIds));
        frags.add(buildRefFragment("deals", "org_id", orgIds));
        frags.add(buildTextFragment("deals", "title", titles));
        frags.add(buildDoubleFragment("deals", "amount", amounts, null));
        frags.add(buildTextFragment("deals", "status", statuses));
        return frags;
    }

    /** Generate activity fragments. */
    public List<Fragment> generateActivities(int contactCount, int dealCount) {
        int n = size.contacts; // activities ~ contacts count
        long[] ids        = new long[n];
        long[] contactIds = new long[n];
        long[] dealIds    = new long[n]; // some null
        String[] types    = new String[n];
        String[] notes    = new String[n];
        long[] occurredMs = new long[n];

        ColumnDescriptor cRef = CrmSchemaBuilder.activities().column("contact_id");
        ColumnDescriptor dRef = CrmSchemaBuilder.activities().column("deal_id");
        String[] typeList = {"CALL","EMAIL","MEETING","DEMO","FOLLOW_UP"};
        long now = System.currentTimeMillis();

        for (int i = 0; i < n; i++) {
            ids[i]        = i + 1L;
            contactIds[i] = cRef.encodeReference(FRAG_ID, rng.nextInt(contactCount));
            dealIds[i]    = rng.nextDouble() < 0.7
                ? dRef.encodeReference(FRAG_ID, rng.nextInt(dealCount))
                : 0L; // 0 = null
            types[i]      = typeList[rng.nextInt(typeList.length)];
            notes[i]      = "Activity note " + (i + 1);
            occurredMs[i] = now - rng.nextLong(365L * 24 * 3600 * 1000);
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("activities", "id", ids));
        frags.add(buildRefFragment("activities", "contact_id", contactIds));
        frags.add(buildRefOrNullFragment("activities", "deal_id", dealIds));
        frags.add(buildTextFragment("activities", "type", types));
        frags.add(buildTextFragment("activities", "notes", notes));
        frags.add(buildLongFragment("activities", "occurred_ms", occurredMs));
        return frags;
    }

    /** Generate invoice fragments (one per deal). */
    public List<Fragment> generateInvoices(int dealCount) {
        int n = dealCount;
        long[] ids        = new long[n];
        long[] dealIds    = new long[n];
        long[] issuedMs   = new long[n];
        long[] dueMs      = new long[n];
        double[] amounts  = new double[n];
        boolean[] paid    = new boolean[n];

        ColumnDescriptor dRef = CrmSchemaBuilder.invoices().column("deal_id");
        long now = System.currentTimeMillis();

        for (int i = 0; i < n; i++) {
            ids[i]     = i + 1L;
            dealIds[i] = dRef.encodeReference(FRAG_ID, i % Math.max(1, dealCount));
            issuedMs[i] = now - rng.nextLong(180L * 24 * 3600 * 1000);
            dueMs[i]   = issuedMs[i] + 30L * 24 * 3600 * 1000;
            amounts[i] = 100.0 + rng.nextDouble() * 100_000.0;
            paid[i]    = rng.nextBoolean();
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("invoices", "id", ids));
        frags.add(buildRefFragment("invoices", "deal_id", dealIds));
        frags.add(buildLongFragment("invoices", "issued_ms", issuedMs));
        frags.add(buildLongFragment("invoices", "due_ms", dueMs));
        frags.add(buildDoubleFragment("invoices", "total_amount", amounts, null));
        frags.add(buildBooleanFragment("invoices", "paid", paid));
        return frags;
    }

    /** Generate invoice_line fragments. */
    public List<Fragment> generateInvoiceLines(int invoiceCount, int productCount) {
        int n = Math.max(invoiceCount, 1) * 2; // ~2 lines per invoice
        long[] ids       = new long[n];
        long[] invIds    = new long[n];
        long[] prodIds   = new long[n];
        int[] quantities = new int[n];
        double[] totals  = new double[n];

        ColumnDescriptor iRef = CrmSchemaBuilder.invoiceLines().column("invoice_id");
        ColumnDescriptor pRef = CrmSchemaBuilder.invoiceLines().column("product_id");

        for (int i = 0; i < n; i++) {
            ids[i]       = i + 1L;
            invIds[i]    = iRef.encodeReference(FRAG_ID, rng.nextInt(Math.max(1, invoiceCount)));
            prodIds[i]   = pRef.encodeReference(FRAG_ID, rng.nextInt(Math.max(1, productCount)));
            quantities[i] = 1 + rng.nextInt(10);
            totals[i]    = 10.0 + rng.nextDouble() * 10_000.0;
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("invoice_lines", "id", ids));
        frags.add(buildRefFragment("invoice_lines", "invoice_id", invIds));
        frags.add(buildRefFragment("invoice_lines", "product_id", prodIds));
        frags.add(buildIntFragment("invoice_lines", "quantity", quantities));
        frags.add(buildDoubleFragment("invoice_lines", "line_total", totals, null));
        return frags;
    }

    /** Generate product fragments. */
    public List<Fragment> generateProducts() {
        int n = Math.max(50, size.orgs / 10);
        long[] ids        = new long[n];
        String[] names    = new String[n];
        String[] skus     = new String[n];
        double[] prices   = new double[n];
        String[] categories = new String[n];
        String[] catList = {"Software","Hardware","Service","Support","Consulting"};

        for (int i = 0; i < n; i++) {
            ids[i]      = i + 1L;
            names[i]    = "Product_" + (i + 1);
            skus[i]     = "SKU-" + String.format("%05d", i + 1);
            prices[i]   = 9.99 + rng.nextDouble() * 9990.0;
            categories[i] = catList[i % catList.length];
        }

        List<Fragment> frags = new ArrayList<>();
        frags.add(buildLongFragment("products", "id", ids));
        frags.add(buildTextFragment("products", "name", names));
        frags.add(buildTextFragment("products", "sku", skus));
        frags.add(buildDoubleFragment("products", "unit_price", prices, null));
        frags.add(buildTextFragment("products", "category", categories));
        return frags;
    }

    // ── Fixed-size column fragment builders ───────────────────────────────────

    private Fragment buildLongFragment(String table, String column, long[] values) {
        int n = values.length;
        int entrySize = 1 + 8;
        byte[] data = new byte[n * entrySize];
        long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            data[off] = 2; // PRESENT_HAS_VALUE
            long enc = values[i] ^ Long.MIN_VALUE;
            writeLongBE(data, off + 1, enc);
            if (values[i] < min) min = values[i];
            if (values[i] > max) max = values[i];
        }
        byte[] minB = encodeLong(min);
        byte[] maxB = encodeLong(max);
        return makeFragment(table, column, data, minB, maxB, n);
    }

    private Fragment buildRefFragment(String table, String column, long[] refs) {
        // References are stored same as LONG (comparable encoding)
        return buildLongFragment(table, column, refs);
    }

    /** Build a REFERENCE fragment where 0 means null. */
    private Fragment buildRefOrNullFragment(String table, String column, long[] refs) {
        int n = refs.length;
        int entrySize = 1 + 8;
        byte[] data = new byte[n * entrySize];
        long min = Long.MAX_VALUE, max = Long.MIN_VALUE;
        boolean hasValue = false;
        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            if (refs[i] == 0L) {
                data[off] = 1; // NULL
            } else {
                data[off] = 2; // PRESENT_HAS_VALUE
                long enc = refs[i] ^ Long.MIN_VALUE;
                writeLongBE(data, off + 1, enc);
                if (refs[i] < min) min = refs[i];
                if (refs[i] > max) max = refs[i];
                hasValue = true;
            }
        }
        byte[] minB = hasValue ? encodeLong(min) : null;
        byte[] maxB = hasValue ? encodeLong(max) : null;
        return makeFragment(table, column, data, minB, maxB, n);
    }

    private Fragment buildDoubleFragment(String table, String column, double[] values, boolean[] nullMask) {
        int n = values.length;
        int entrySize = 1 + 8;
        byte[] data = new byte[n * entrySize];
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            boolean isNull = nullMask != null && nullMask[i];
            if (isNull) {
                data[off] = 1;
            } else {
                data[off] = 2;
                long bits = Double.doubleToRawLongBits(values[i]);
                if ((bits & Long.MIN_VALUE) != 0) bits = ~bits; else bits ^= Long.MIN_VALUE;
                writeLongBE(data, off + 1, bits);
                if (values[i] < min) min = values[i];
                if (values[i] > max) max = values[i];
            }
        }
        byte[] minB = encodeDouble(min);
        byte[] maxB = encodeDouble(max);
        return makeFragment(table, column, data, minB, maxB, n);
    }

    private Fragment buildBooleanFragment(String table, String column, boolean[] values) {
        int n = values.length;
        int entrySize = 1 + 1;
        byte[] data = new byte[n * entrySize];
        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            data[off] = 2; // PRESENT_HAS_VALUE
            data[off + 1] = values[i] ? (byte) 1 : (byte) 0;
        }
        return makeFragment(table, column, data, new byte[]{0}, new byte[]{1}, n);
    }

    private Fragment buildIntFragment(String table, String column, int[] values) {
        int n = values.length;
        int entrySize = 1 + 4;
        byte[] data = new byte[n * entrySize];
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            int off = i * entrySize;
            data[off] = 2;
            int enc = values[i] ^ 0x80000000;
            data[off+1] = (byte)(enc >> 24); data[off+2] = (byte)(enc >> 16);
            data[off+3] = (byte)(enc >> 8);  data[off+4] = (byte)enc;
            if (values[i] < min) min = values[i];
            if (values[i] > max) max = values[i];
        }
        byte[] minB = encodeInt(min);
        byte[] maxB = encodeInt(max);
        return makeFragment(table, column, data, minB, maxB, n);
    }

    private static byte[] encodeInt(int v) {
        int enc = v ^ 0x80000000;
        byte[] b = new byte[4];
        b[0] = (byte)(enc >> 24); b[1] = (byte)(enc >> 16);
        b[2] = (byte)(enc >> 8);  b[3] = (byte)enc;
        return b;
    }

    // ── Variable-size (TEXT) column fragment builder ───────────────────────────

    private Fragment buildTextFragment(String table, String column, String[] values) {
        int n = values.length;
        List<byte[]> entries = new ArrayList<>(n);
        String minVal = null, maxVal = null;

        for (String v : values) {
            byte[] utf8 = v.getBytes(StandardCharsets.UTF_8);
            ByteBuffer eb = ByteBuffer.allocate(1 + 4 + utf8.length).order(ByteOrder.LITTLE_ENDIAN);
            eb.put((byte) 2); // PRESENT_HAS_VALUE
            eb.putInt(utf8.length);
            eb.put(utf8);
            entries.add(eb.array());
            if (minVal == null || v.compareTo(minVal) < 0) minVal = v;
            if (maxVal == null || v.compareTo(maxVal) > 0) maxVal = v;
        }

        int[] offsets = new int[n];
        int off = 0;
        for (int i = 0; i < n; i++) { offsets[i] = off; off += entries.get(i).length; }
        ByteBuffer out = ByteBuffer.allocate(4 + n * 4 + off).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(n);
        for (int o : offsets) out.putInt(o);
        for (byte[] e : entries) out.put(e);
        byte[] data = out.array();

        byte[] minB = minVal != null ? minVal.getBytes(StandardCharsets.UTF_8) : null;
        byte[] maxB = maxVal != null ? maxVal.getBytes(StandardCharsets.UTF_8) : null;
        return makeFragment(table, column, data, minB, maxB, n);
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private Fragment makeFragment(String table, String column, byte[] data,
                                   byte[] minVal, byte[] maxVal, int count) {
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            minVal, maxVal,
            count, count, 0, 0, 0,
            StructuredFragmentMeta.FragmentState.NEW,
            System.currentTimeMillis(), null);
        FragmentId id = new FragmentId(SNAPSHOT, CrmSchemaBuilder.NS, table, column, FRAG_ID);
        return Fragment.structured(id, data, meta);
    }

    private static void writeLongBE(byte[] buf, int off, long v) {
        buf[off]   = (byte)(v >> 56); buf[off+1] = (byte)(v >> 48);
        buf[off+2] = (byte)(v >> 40); buf[off+3] = (byte)(v >> 32);
        buf[off+4] = (byte)(v >> 24); buf[off+5] = (byte)(v >> 16);
        buf[off+6] = (byte)(v >> 8);  buf[off+7] = (byte) v;
    }

    private static byte[] encodeLong(long v) {
        long enc = v ^ Long.MIN_VALUE;
        byte[] b = new byte[8];
        writeLongBE(b, 0, enc);
        return b;
    }

    private static byte[] encodeDouble(double v) {
        long bits = Double.doubleToRawLongBits(v);
        if ((bits & Long.MIN_VALUE) != 0) bits = ~bits; else bits ^= Long.MIN_VALUE;
        byte[] b = new byte[8];
        writeLongBE(b, 0, bits);
        return b;
    }

    private String randomWord(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append((char)('a' + rng.nextInt(26)));
        return sb.toString();
    }
}
