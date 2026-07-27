package ssg.mdb.sql.core;

import ssg.mdb.api.ColumnDescriptor;
import ssg.mdb.api.ColumnType;
import ssg.mdb.sql.api.SqlTypeRegistry;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Default SQL type name to {@link ColumnDescriptor} mapping.
 *
 * <p>Normalizes type names to uppercase before lookup. Type parameters (precision, scale,
 * length) are applied to the builder when provided.
 */
public class DefaultSqlTypeRegistry implements SqlTypeRegistry {

    /** Factory: (param1, param2) → pre-configured builder (name must still be set to a placeholder). */
    private static final Map<String, BiFunction<Integer, Integer, ColumnDescriptor.Builder>> REGISTRY = new HashMap<>();

    static {
        // Integer types
        reg("INTEGER",    (p, s) -> ColumnDescriptor.builder("_", ColumnType.INT));
        reg("INT",        (p, s) -> ColumnDescriptor.builder("_", ColumnType.INT));
        reg("TINYINT",    (p, s) -> ColumnDescriptor.builder("_", ColumnType.BYTE));
        reg("SMALLINT",   (p, s) -> ColumnDescriptor.builder("_", ColumnType.INT));
        reg("BIGINT",     (p, s) -> ColumnDescriptor.builder("_", ColumnType.LONG));

        // Floating point
        reg("FLOAT",      (p, s) -> ColumnDescriptor.builder("_", ColumnType.DOUBLE));
        reg("REAL",       (p, s) -> ColumnDescriptor.builder("_", ColumnType.DOUBLE));
        reg("DOUBLE PRECISION", (p, s) -> ColumnDescriptor.builder("_", ColumnType.DOUBLE));
        reg("DOUBLE",     (p, s) -> ColumnDescriptor.builder("_", ColumnType.DOUBLE));

        // Decimal
        reg("DECIMAL",    (p, s) -> {
            ColumnDescriptor.Builder b = ColumnDescriptor.builder("_", ColumnType.DECIMAL);
            if (p != null) b.precision(p);
            if (s != null) b.scale(s);
            return b;
        });
        reg("NUMERIC",    (p, s) -> {
            ColumnDescriptor.Builder b = ColumnDescriptor.builder("_", ColumnType.DECIMAL);
            if (p != null) b.precision(p);
            if (s != null) b.scale(s);
            return b;
        });

        // Text
        reg("VARCHAR",    (p, s) -> {
            ColumnDescriptor.Builder b = ColumnDescriptor.builder("_", ColumnType.TEXT);
            if (p != null) b.maxLength(p);
            return b;
        });
        reg("CHARACTER VARYING", (p, s) -> {
            ColumnDescriptor.Builder b = ColumnDescriptor.builder("_", ColumnType.TEXT);
            if (p != null) b.maxLength(p);
            return b;
        });
        reg("CHAR",       (p, s) -> {
            ColumnDescriptor.Builder b = ColumnDescriptor.builder("_", ColumnType.TEXT);
            if (p != null) b.maxLength(p);
            return b;
        });
        reg("TEXT",       (p, s) -> ColumnDescriptor.builder("_", ColumnType.TEXT));

        // Boolean
        reg("BOOLEAN",    (p, s) -> ColumnDescriptor.builder("_", ColumnType.BOOLEAN));
        reg("BOOL",       (p, s) -> ColumnDescriptor.builder("_", ColumnType.BOOLEAN));

        // Temporal (stored as LONG millis/micros)
        reg("DATE",       (p, s) -> ColumnDescriptor.builder("_", ColumnType.LONG).sqlTypeName("DATE"));
        reg("TIME",       (p, s) -> ColumnDescriptor.builder("_", ColumnType.LONG).sqlTypeName("TIME"));
        reg("TIMESTAMP",  (p, s) -> ColumnDescriptor.builder("_", ColumnType.LONG).sqlTypeName("TIMESTAMP"));

        // Binary
        reg("BLOB",       (p, s) -> ColumnDescriptor.builder("_", ColumnType.BYTE_ARRAY));
        reg("BINARY",     (p, s) -> ColumnDescriptor.builder("_", ColumnType.BYTE_ARRAY));
        reg("VARBINARY",  (p, s) -> {
            ColumnDescriptor.Builder b = ColumnDescriptor.builder("_", ColumnType.BYTE_ARRAY);
            if (p != null) b.maxBytes(p);
            return b;
        });
    }

    private static void reg(String name, BiFunction<Integer, Integer, ColumnDescriptor.Builder> factory) {
        REGISTRY.put(name.toUpperCase(), factory);
    }

    @Override
    public ColumnDescriptor.Builder fromSqlType(String typeName, Integer param1, Integer param2) {
        if (typeName == null) throw new IllegalArgumentException("typeName must not be null");
        String upper = typeName.trim().toUpperCase();
        BiFunction<Integer, Integer, ColumnDescriptor.Builder> factory = REGISTRY.get(upper);
        if (factory == null) throw new IllegalArgumentException("Unknown SQL type: " + typeName);
        return factory.apply(param1, param2);
    }

    @Override
    public String toSqlTypeName(ColumnDescriptor descriptor) {
        if (descriptor.sqlTypeName() != null) return descriptor.sqlTypeName();
        return switch (descriptor.type()) {
            case INT       -> "INTEGER";
            case BYTE      -> "TINYINT";
            case LONG      -> "BIGINT";
            case DOUBLE    -> "DOUBLE";
            case TEXT      -> descriptor.maxLength() != null
                              ? "VARCHAR(" + descriptor.maxLength() + ")"
                              : "TEXT";
            case BOOLEAN   -> "BOOLEAN";
            case BYTE_ARRAY -> descriptor.maxBytes() != null
                              ? "VARBINARY(" + descriptor.maxBytes() + ")"
                              : "BLOB";
            case DECIMAL   -> (descriptor.precision() != null && descriptor.scale() != null)
                              ? "DECIMAL(" + descriptor.precision() + "," + descriptor.scale() + ")"
                              : "DECIMAL";
            case CHAR      -> "CHAR";
            case REFERENCE -> "BIGINT";
        };
    }
}
