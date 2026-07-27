package ssg.mdb.api;

/** Validates structured fragment metadata before commit. */
public final class StructuredFragmentValidator {

    private StructuredFragmentValidator() {}

    /**
     * Validate metadata for a fragment being committed.
     * On commit: countInserted, countModified, countUpserted must all be 0.
     * On commit: no row may have FLAG_MODIFIED.
     *
     * @throws MdbException if validation fails
     */
    public static void validateForCommit(StructuredFragmentMeta meta) throws MdbException {
        if (meta.countInserted() != 0 || meta.countModified() != 0 || meta.countUpserted() != 0) {
            throw new MdbException("Committed structured fragment must have zero inserted/modified/upserted counts");
        }
        if (meta.rowFlags() != null) {
            for (int i = 0; i < meta.countAll(); i++) {
                if (StructuredFragmentMeta.isModified(meta.rowFlag(i))) {
                    throw new MdbException("Committed structured fragment must not have MODIFIED row flags (row " + i + ")");
                }
            }
        }
    }
}
