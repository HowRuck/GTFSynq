package org.example.gtfsynq.shared.validation;

/// Type identifiers for validation findings, used for filtering in the console.
///
/// Row-level YAVI violations carry their YAVI message key as the type (for example
/// {@code "gtfs.latitude"}); file-level and referential checks use the constants defined here.
public final class ValidationTypes {

    private ValidationTypes() {}

    // File-level problems (always reject the archive).
    public static final String MISSING_FILE = "missing_file";
    public static final String EMPTY_FILE = "empty_file";
    public static final String MISSING_COLUMN = "missing_column";
    public static final String DUPLICATED_COLUMN = "duplicated_column";
    public static final String EMPTY_COLUMN_NAME = "empty_column_name";
    public static final String CSV_PARSE_ERROR = "csv_parse_error";

    // Row-level referential and structural problems.
    public static final String DUPLICATE_KEY = "duplicate_key";
    public static final String FOREIGN_KEY = "foreign_key";
    public static final String STOP_SEQUENCE_DECREASING = "stop_sequence_decreasing";

    // Service coverage problems.
    public static final String MISSING_CALENDAR = "missing_calendar";
    public static final String NO_SERVICE_IDS = "no_service_ids";

    // Advisory warnings (never reject the archive).
    public static final String OUTSIDE_EUROPE = "outside_europe";
}
