package ssg.mdb.api;

/** Thrown when type validation fails during transaction commit. */
public class TypeValidationException extends MdbException {

    private final ValidationReport report;

    public TypeValidationException(ValidationReport report) {
        super("Type validation failed: " + report.errors().size() + " error(s)");
        this.report = report;
    }

    public ValidationReport report() { return report; }
}
