package ssg.mdb.api;

/** Result of a vacuum operation. */
public record VacuumResult(
    int  tablesProcessed,
    long fragmentsBefore,
    long fragmentsAfter,
    long rowsBefore,
    long rowsAfter,
    long referencesUpdated,
    long rowsDeletedCascade,
    long durationMs
) {}
