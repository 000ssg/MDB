package ssg.mdb.api;

/**
 * Sentinel for "no value provided" — distinct from {@code null} (which means
 * "explicitly store a null / absent value in the DB").
 *
 * <p>Used in client-side APIs wherever a column value may be:
 * <ul>
 *   <li>{@code NO_VALUE} — client did not supply a value for this field; row flag = {@code FLAG_NO_VALUE}</li>
 *   <li>{@code null}     — client explicitly sets the field to null; row flag = {@code FLAG_NULL_VALUE}</li>
 *   <li>a typed value    — row flag = {@code FLAG_NOT_CHANGED} or {@code FLAG_MODIFIED}</li>
 * </ul>
 *
 * <p>This is a client-side concept only. Fragments on disk never store NO_VALUE;
 * it is mapped to {@code FLAG_NO_VALUE} in the row flags before serialization.
 */
public final class NoValue {
    public static final NoValue INSTANCE = new NoValue();
    private NoValue() {}
    @Override public String toString() { return "NO_VALUE"; }
}
