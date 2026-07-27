package ssg.mdb.api;

import java.util.List;

/** Result of a type validation pass. */
public record ValidationReport(boolean passed, List<ValidationError> errors) {

    public record ValidationError(long rowIndex, String columnName, String fragmentPath, String message) {}

    public static ValidationReport ok() { return new ValidationReport(true, List.of()); }

    public static ValidationReport fail(List<ValidationError> errors) {
        return new ValidationReport(false, List.copyOf(errors));
    }
}
