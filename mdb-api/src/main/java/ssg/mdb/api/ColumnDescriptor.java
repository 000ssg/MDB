package ssg.mdb.api;

/**
 * Describes a column's type and constraints.
 *
 * <p>Derived from base types by applying restrictions. All restriction fields
 * are Optional-style — null means "not restricted / no default".
 */
public record ColumnDescriptor(
    String      name,
    ColumnType  type,

    // Shared restrictions
    boolean     nullable,       // default true
    Object      defaultValue,   // null = no default; must be compatible with type

    // TEXT restrictions
    Integer     maxLength,      // max character count (TEXT only)
    String      pattern,        // regex pattern for TEXT validation (TEXT only)

    // Numeric restrictions
    Number      minValue,       // inclusive minimum (BYTE, INT, LONG, DOUBLE)
    Number      maxValue,       // inclusive maximum (BYTE, INT, LONG, DOUBLE)

    // REFERENCE encoding
    String      referencedNamespace, // namespace of referenced table (REFERENCE only)
    String      referencedTable,     // table name (REFERENCE only)
    int         rowBits,         // bits allocated to row index (REFERENCE only; default 32; range 1-62)
    // fragmentBits = 63 - rowBits  (MSB is always 0, so 63 usable bits total)

    // BYTE_ARRAY restrictions
    Integer     maxBytes,       // max byte array length (BYTE_ARRAY only)

    // DECIMAL restrictions
    Integer     scale,          // DECIMAL only: digits after decimal point (null = unspecified)
    Integer     precision,      // DECIMAL only: total significant digits (null = unspecified)

    // SQL metadata
    String      sqlTypeName,    // original SQL type string, e.g. "TIMESTAMP", "DECIMAL(10,2)"

    // Index / uniqueness flags
    boolean     indexed,        // values are rank-prefixed within fragment; enables fast search
    boolean     unique,         // single-column primary key (indexed implied)
    boolean     compositeUnique, // this column participates in a multi-column primary key

    // Referential integrity
    boolean     cascadeDelete   // REFERENCE columns only: cascade deletes to referring rows
) {
    /** Fragment bits = 63 - rowBits. */
    public int fragmentBits() { return 63 - rowBits; }

    /** Maximum row index value for this reference type. */
    public long maxRowIndex()  { return (1L << rowBits) - 1; }

    /** Maximum fragment ID for this reference type. */
    public long maxFragmentId() { return (1L << fragmentBits()) - 1; }

    /** Encode a reference from fragment ID and row index. Returns 0 if invalid. */
    public long encodeReference(long fragmentId, long rowIndex) {
        if (fragmentId <= 0 || fragmentId > maxFragmentId()) return 0;
        if (rowIndex < 0 || rowIndex > maxRowIndex()) return 0;
        return (fragmentId << rowBits) | rowIndex;
    }

    /** Decode fragment ID from a reference long. */
    public long decodeFragmentId(long ref) { return ref >>> rowBits; }

    /** Decode row index from a reference long. */
    public long decodeRowIndex(long ref)   { return ref & maxRowIndex(); }

    /** Validate a reference value: not 0, MSB not set, fragment part >= 1. */
    public boolean isValidReference(long ref) {
        return ref > 0 && (ref & Long.MIN_VALUE) == 0 && decodeFragmentId(ref) >= 1;
    }

    public static Builder builder(String name, ColumnType type) { return new Builder(name, type); }

    public static class Builder {
        private final String name;
        private final ColumnType type;
        private boolean nullable = true;
        private Object defaultValue;
        private Integer maxLength;
        private String pattern;
        private Number minValue, maxValue;
        private String referencedNamespace, referencedTable;
        private int rowBits = 32;
        private Integer maxBytes;
        private boolean indexed = false;
        private boolean unique = false;
        private boolean compositeUnique = false;
        private boolean cascadeDelete = false;
        private Integer scale;
        private Integer precision;
        private String  sqlTypeName;

        private Builder(String name, ColumnType type) { this.name = name; this.type = type; }
        public Builder nullable(boolean v) { nullable = v; return this; }
        public Builder defaultValue(Object v) { defaultValue = v; return this; }
        public Builder maxLength(int v) { maxLength = v; return this; }
        public Builder pattern(String v) { pattern = v; return this; }
        public Builder minValue(Number v) { minValue = v; return this; }
        public Builder maxValue(Number v) { maxValue = v; return this; }
        public Builder referencedTable(String ns, String tbl) { referencedNamespace = ns; referencedTable = tbl; return this; }
        public Builder rowBits(int v) { rowBits = v; return this; }
        public Builder maxBytes(int v) { maxBytes = v; return this; }
        public Builder indexed(boolean v)         { indexed = v; return this; }
        public Builder unique(boolean v)          { unique = v; return this; }
        public Builder compositeUnique(boolean v) { compositeUnique = v; return this; }
        public Builder cascadeDelete(boolean v)   { cascadeDelete = v; return this; }
        public Builder scale(Integer v)           { scale = v; return this; }
        public Builder precision(Integer v)       { precision = v; return this; }
        public Builder sqlTypeName(String v)      { sqlTypeName = v; return this; }
        public ColumnDescriptor build() {
            // unique/compositeUnique/REFERENCE implies indexed
            boolean idx = indexed || unique || compositeUnique || type == ColumnType.REFERENCE;
            return new ColumnDescriptor(name, type, nullable, defaultValue,
                maxLength, pattern, minValue, maxValue,
                referencedNamespace, referencedTable, rowBits, maxBytes,
                scale, precision, sqlTypeName,
                idx, unique, compositeUnique, cascadeDelete);
        }
    }
}
