package ssg.mdb.core;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ssg.mdb.api.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * File-backed {@link TableDescriptorStore} using Jackson JSON serialization.
 *
 * <p>Stores as {@code <basePath>/<snapshot>/<namespace>/<table>/_schema.json}.
 * The snapshot component is "_live" when snapshot is empty or null.
 */
public class JsonTableDescriptorStore implements TableDescriptorStore {

    private final Path basePath;
    private final ObjectMapper mapper;

    public JsonTableDescriptorStore(Path basePath) {
        this.basePath = basePath;
        this.mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public TableDescriptor load(String snapshot, String namespace, String table) throws MdbException {
        Path file = schemaPath(snapshot, namespace, table);
        if (!Files.exists(file)) {
            // Fall back to _live snapshot
            if (snapshot != null && !snapshot.isBlank()) {
                file = schemaPath("", namespace, table);
            }
            if (!Files.exists(file)) return null;
        }
        try {
            return deserialize(file, namespace, table);
        } catch (IOException e) {
            throw new MdbException("Failed to load table descriptor from " + file, e);
        }
    }

    @Override
    public void save(String snapshot, TableDescriptor descriptor) throws MdbException {
        Path file = schemaPath(snapshot, descriptor.namespace(), descriptor.table());
        try {
            Files.createDirectories(file.getParent());
            byte[] json = mapper.writeValueAsBytes(serialize(descriptor));
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, json, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new MdbException("Failed to save table descriptor to " + file, e);
        }
    }

    private Path schemaPath(String snapshot, String namespace, String table) {
        String snapshotPart = (snapshot == null || snapshot.isBlank()) ? "_live" : snapshot;
        return basePath.resolve(snapshotPart).resolve(namespace).resolve(table).resolve("_schema.json");
    }

    // ── serialization ─────────────────────────────────────────────────────────

    private ObjectNode serialize(TableDescriptor td) {
        ObjectNode root = mapper.createObjectNode();
        root.put("namespace", td.namespace());
        root.put("table", td.table());
        var cols = root.putArray("columns");
        for (ColumnDescriptor cd : td.columns()) {
            ObjectNode col = mapper.createObjectNode();
            col.put("name", cd.name());
            col.put("type", cd.type().name());
            col.put("nullable", cd.nullable());
            col.put("rowBits", cd.rowBits());
            if (cd.defaultValue() != null) col.put("defaultValue", cd.defaultValue().toString());
            if (cd.maxLength() != null)    col.put("maxLength", cd.maxLength());
            if (cd.pattern() != null)      col.put("pattern", cd.pattern());
            if (cd.minValue() != null)     col.put("minValue", cd.minValue().doubleValue());
            if (cd.maxValue() != null)     col.put("maxValue", cd.maxValue().doubleValue());
            if (cd.referencedNamespace() != null) col.put("referencedNamespace", cd.referencedNamespace());
            if (cd.referencedTable() != null)     col.put("referencedTable", cd.referencedTable());
            if (cd.maxBytes() != null)     col.put("maxBytes", cd.maxBytes());
            if (cd.scale() != null)        col.put("scale", cd.scale());
            if (cd.precision() != null)    col.put("precision", cd.precision());
            if (cd.sqlTypeName() != null)  col.put("sqlTypeName", cd.sqlTypeName());
            if (cd.indexed())         col.put("indexed", true);
            if (cd.unique())          col.put("unique", true);
            if (cd.compositeUnique()) col.put("compositeUnique", true);
            if (cd.cascadeDelete())   col.put("cascadeDelete", true);
            cols.add(col);
        }
        return root;
    }

    private TableDescriptor deserialize(Path file, String namespace, String table) throws IOException {
        JsonNode root = mapper.readTree(file.toFile());
        String ns = root.has("namespace") ? root.get("namespace").asText() : namespace;
        String tbl = root.has("table") ? root.get("table").asText() : table;
        List<ColumnDescriptor> columns = new ArrayList<>();
        JsonNode colsNode = root.get("columns");
        if (colsNode != null && colsNode.isArray()) {
            for (JsonNode col : colsNode) {
                String name = col.get("name").asText();
                ColumnType type = ColumnType.valueOf(col.get("type").asText());
                ColumnDescriptor.Builder b = ColumnDescriptor.builder(name, type);
                if (col.has("nullable")) b.nullable(col.get("nullable").asBoolean(true));
                if (col.has("rowBits"))  b.rowBits(col.get("rowBits").asInt(32));
                if (col.has("maxLength")) b.maxLength(col.get("maxLength").asInt());
                if (col.has("pattern"))   b.pattern(col.get("pattern").asText());
                if (col.has("minValue"))  b.minValue(col.get("minValue").doubleValue());
                if (col.has("maxValue"))  b.maxValue(col.get("maxValue").doubleValue());
                if (col.has("referencedNamespace") && col.has("referencedTable"))
                    b.referencedTable(col.get("referencedNamespace").asText(),
                                      col.get("referencedTable").asText());
                if (col.has("maxBytes")) b.maxBytes(col.get("maxBytes").asInt());
                if (col.has("indexed"))         b.indexed(col.get("indexed").asBoolean(false));
                if (col.has("unique"))          b.unique(col.get("unique").asBoolean(false));
                if (col.has("compositeUnique")) b.compositeUnique(col.get("compositeUnique").asBoolean(false));
                if (col.has("cascadeDelete"))   b.cascadeDelete(col.get("cascadeDelete").asBoolean(false));
                if (col.has("scale"))       b.scale(col.get("scale").asInt());
                if (col.has("precision"))   b.precision(col.get("precision").asInt());
                if (col.has("sqlTypeName")) b.sqlTypeName(col.get("sqlTypeName").asText());
                columns.add(b.build());
            }
        }
        return new TableDescriptor(ns, tbl, List.copyOf(columns));
    }
}
