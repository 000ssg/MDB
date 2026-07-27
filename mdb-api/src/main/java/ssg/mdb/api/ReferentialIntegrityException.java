package ssg.mdb.api;

import java.util.List;
import java.util.Map;

/**
 * Thrown when a referential integrity constraint would be violated.
 *
 * <p>For example: dropping a table that is referenced by other tables
 * without cascade delete configured.
 */
public class ReferentialIntegrityException extends MdbException {

    private final String targetTable;
    private final Map<String, List<String>> referringColumns; // table -> column list

    public ReferentialIntegrityException(String targetTable,
                                          Map<String, List<String>> referringColumns) {
        super("Referential integrity violation: table '" + targetTable
            + "' is referenced by " + referringColumns);
        this.targetTable = targetTable;
        this.referringColumns = Map.copyOf(referringColumns);
    }

    public ReferentialIntegrityException(String message) {
        super(message);
        this.targetTable = null;
        this.referringColumns = Map.of();
    }

    public String targetTable() { return targetTable; }
    public Map<String, List<String>> referringColumns() { return referringColumns; }
}
