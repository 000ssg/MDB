package ssg.mdb.api;

import java.util.List;

/**
 * Request to vacuum (compact) one or more tables.
 *
 * <p>Vacuum reassigns fragment IDs to be consecutive starting from 1,
 * and updates all REFERENCE columns in other tables that point to vacuumed tables.
 */
public record VacuumRequest(
    String       snapshot,
    String       namespace,   // required for TABLE / TABLES / NAMESPACE
    List<String> tables,      // required for TABLE / TABLES; null means all in scope
    VacuumScope  scope
) {
    public static VacuumRequest table(String snap, String ns, String table) {
        return new VacuumRequest(snap, ns, List.of(table), VacuumScope.TABLE);
    }

    public static VacuumRequest tables(String snap, String ns, List<String> tables) {
        return new VacuumRequest(snap, ns, List.copyOf(tables), VacuumScope.TABLES);
    }

    public static VacuumRequest namespace(String snap, String ns) {
        return new VacuumRequest(snap, ns, null, VacuumScope.NAMESPACE);
    }

    public static VacuumRequest db(String snap) {
        return new VacuumRequest(snap, null, null, VacuumScope.DB);
    }
}
