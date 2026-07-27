package ssg.mdb.sql.api;

import ssg.mdb.api.ColumnDescriptor;

/**
 * Maps SQL type names to {@link ColumnDescriptor.Builder} instances and vice-versa.
 */
public interface SqlTypeRegistry {

    /**
     * Create a builder pre-configured for the given SQL type.
     *
     * @param typeName  SQL type name, e.g. "VARCHAR", "DECIMAL", "TIMESTAMP"
     * @param param1    first type parameter (e.g. precision for DECIMAL, length for VARCHAR), or null
     * @param param2    second type parameter (e.g. scale for DECIMAL), or null
     * @return a builder for the column (name must still be set)
     * @throws IllegalArgumentException if the type is not recognised
     */
    ColumnDescriptor.Builder fromSqlType(String typeName, Integer param1, Integer param2);

    /**
     * Derive a SQL type name from a column descriptor.
     *
     * <p>Checks {@link ColumnDescriptor#sqlTypeName()} first; falls back to deriving from the base type.
     */
    String toSqlTypeName(ColumnDescriptor descriptor);
}
