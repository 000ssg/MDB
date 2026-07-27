package ssg.mdb.api;

/** Base data type for a column. */
public enum ColumnType {
    TEXT,        // UTF-8 string
    BYTE,        // 8-bit signed integer
    CHAR,        // single UTF-16 char (2 bytes)
    INT,         // 32-bit signed integer
    LONG,        // 64-bit signed integer
    DOUBLE,      // 64-bit IEEE 754 double
    BOOLEAN,     // 1-bit / 1-byte boolean
    REFERENCE,   // 64-bit reference: upper bits = fragment ID, lower bits = row index within fragment
    BYTE_ARRAY,  // opaque byte array
    DECIMAL      // arbitrary-precision decimal (java.math.BigDecimal); variable-size comparable encoding
}
