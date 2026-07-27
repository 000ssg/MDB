package ssg.mdb.sql.core;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.ColumnDescriptor;
import ssg.mdb.api.ColumnType;

import static org.assertj.core.api.Assertions.*;

@Tag("unit")
class DefaultSqlTypeRegistryTest {

    private final DefaultSqlTypeRegistry registry = new DefaultSqlTypeRegistry();

    @Test
    void integerTypes() {
        assertThat(registry.fromSqlType("INTEGER", null, null).build().type()).isEqualTo(ColumnType.INT);
        assertThat(registry.fromSqlType("INT", null, null).build().type()).isEqualTo(ColumnType.INT);
        assertThat(registry.fromSqlType("TINYINT", null, null).build().type()).isEqualTo(ColumnType.BYTE);
        assertThat(registry.fromSqlType("SMALLINT", null, null).build().type()).isEqualTo(ColumnType.INT);
        assertThat(registry.fromSqlType("BIGINT", null, null).build().type()).isEqualTo(ColumnType.LONG);
    }

    @Test
    void floatingPointTypes() {
        assertThat(registry.fromSqlType("FLOAT", null, null).build().type()).isEqualTo(ColumnType.DOUBLE);
        assertThat(registry.fromSqlType("REAL", null, null).build().type()).isEqualTo(ColumnType.DOUBLE);
        assertThat(registry.fromSqlType("DOUBLE", null, null).build().type()).isEqualTo(ColumnType.DOUBLE);
        assertThat(registry.fromSqlType("DOUBLE PRECISION", null, null).build().type()).isEqualTo(ColumnType.DOUBLE);
    }

    @Test
    void decimalWithPrecisionAndScale() {
        ColumnDescriptor desc = registry.fromSqlType("DECIMAL", 10, 2).build();
        assertThat(desc.type()).isEqualTo(ColumnType.DECIMAL);
        assertThat(desc.precision()).isEqualTo(10);
        assertThat(desc.scale()).isEqualTo(2);
    }

    @Test
    void timestampMapsToLongWithSqlTypeName() {
        ColumnDescriptor desc = registry.fromSqlType("TIMESTAMP", null, null).build();
        assertThat(desc.type()).isEqualTo(ColumnType.LONG);
        assertThat(desc.sqlTypeName()).isEqualTo("TIMESTAMP");
    }

    @Test
    void dateMapsToLong() {
        ColumnDescriptor desc = registry.fromSqlType("DATE", null, null).build();
        assertThat(desc.type()).isEqualTo(ColumnType.LONG);
        assertThat(desc.sqlTypeName()).isEqualTo("DATE");
    }

    @Test
    void varcharWithLength() {
        ColumnDescriptor desc = registry.fromSqlType("VARCHAR", 255, null).build();
        assertThat(desc.type()).isEqualTo(ColumnType.TEXT);
        assertThat(desc.maxLength()).isEqualTo(255);
    }

    @Test
    void textType() {
        assertThat(registry.fromSqlType("TEXT", null, null).build().type()).isEqualTo(ColumnType.TEXT);
    }

    @Test
    void booleanType() {
        assertThat(registry.fromSqlType("BOOLEAN", null, null).build().type()).isEqualTo(ColumnType.BOOLEAN);
        assertThat(registry.fromSqlType("BOOL", null, null).build().type()).isEqualTo(ColumnType.BOOLEAN);
    }

    @Test
    void binaryTypes() {
        assertThat(registry.fromSqlType("BLOB", null, null).build().type()).isEqualTo(ColumnType.BYTE_ARRAY);
        assertThat(registry.fromSqlType("BINARY", null, null).build().type()).isEqualTo(ColumnType.BYTE_ARRAY);
        assertThat(registry.fromSqlType("VARBINARY", null, null).build().type()).isEqualTo(ColumnType.BYTE_ARRAY);
    }

    @Test
    void unknownTypeThrows() {
        assertThatThrownBy(() -> registry.fromSqlType("UNKNOWN_TYPE", null, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toSqlTypeNameDecimalRoundTrip() {
        ColumnDescriptor desc = registry.fromSqlType("DECIMAL", 10, 2).build();
        String sqlName = registry.toSqlTypeName(desc);
        assertThat(sqlName).isEqualTo("DECIMAL(10,2)");
    }

    @Test
    void toSqlTypeNameVarchar() {
        ColumnDescriptor desc = registry.fromSqlType("VARCHAR", 255, null).build();
        assertThat(registry.toSqlTypeName(desc)).isEqualTo("VARCHAR(255)");
    }

    @Test
    void toSqlTypeNameTimestamp() {
        ColumnDescriptor desc = registry.fromSqlType("TIMESTAMP", null, null).build();
        assertThat(registry.toSqlTypeName(desc)).isEqualTo("TIMESTAMP");
    }

    @Test
    void toSqlTypeNameUsesSqlTypeNameField() {
        ColumnDescriptor desc = ColumnDescriptor.builder("col", ColumnType.LONG)
            .sqlTypeName("TIMESTAMP WITH TIME ZONE")
            .build();
        assertThat(registry.toSqlTypeName(desc)).isEqualTo("TIMESTAMP WITH TIME ZONE");
    }

    @Test
    void caseInsensitiveLookup() {
        assertThat(registry.fromSqlType("integer", null, null).build().type()).isEqualTo(ColumnType.INT);
        assertThat(registry.fromSqlType("Decimal", 5, 2).build().type()).isEqualTo(ColumnType.DECIMAL);
    }
}
