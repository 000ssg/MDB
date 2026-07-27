package ssg.mdb.api;

/**
 * Reserved namespace for transient, session-scoped tables.
 *
 * <p>Semantics:
 * <ul>
 *   <li>Fragments in this namespace are NEVER merged into the live snapshot on commit.</li>
 *   <li>They are excluded from delta pushes in distributed mode (remote-only, local to each node).</li>
 *   <li>They are deleted from the tx snapshot on both commit and rollback (normal cleanup).</li>
 *   <li>Tables in other namespaces may NOT have foreign keys referencing _temp tables.</li>
 *   <li>_temp tables MAY reference tables in other namespaces.</li>
 * </ul>
 */
public final class TemporaryNamespace {
    /** The reserved namespace name for temporary tables. */
    public static final String NAME = "_temp";

    /** Returns true if the given namespace name is the temporary namespace. */
    public static boolean isTemporary(String namespace) {
        return NAME.equals(namespace);
    }

    private TemporaryNamespace() {}
}
