package org.example.gtfsynq.shared.validation;

import static org.example.gtfsynq.shared.validation.GtfsStaticFile.AGENCY;
import static org.example.gtfsynq.shared.validation.GtfsStaticFile.ROUTES;
import static org.example.gtfsynq.shared.validation.GtfsStaticFile.STOPS;
import static org.example.gtfsynq.shared.validation.GtfsStaticFile.STOP_TIMES;
import static org.example.gtfsynq.shared.validation.GtfsStaticFile.TRIPS;

import am.ik.yavi.core.ConstraintViolation;
import de.siegmar.fastcsv.reader.CsvParseException;
import de.siegmar.fastcsv.reader.CsvReader;
import de.siegmar.fastcsv.reader.NamedCsvRecord;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.AgencyRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.RouteRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopTimeRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.TripRow;
import org.example.gtfsynq.shared.validation.StaticValidationReport.FileAccumulator;

/// Streaming validator for GTFS static archives.
///
/// Opens the staged ZIP with {@link ZipFile} (random entry access, never the whole archive in
/// memory) and parses one entry at a time with FastCSV ({@code de.siegmar:fastcsv}, RFC-4180, zero
/// runtime dependencies), so memory stays flat regardless of {@code stop_times.txt} size. Each
/// record is mapped through a {@link GtfsStaticColumns} index and checked by the row validators in
/// {@link GtfsStaticValidators}; referential checks, duplicate detection and stop-sequence
/// monotonicity run inline against id indexes gathered in the same pass, so each entry is read once.
///
/// Files are validated in {@link GtfsStaticFile} declaration order, which puts the dimension files
/// before {@code stop_times} to match foreign-key direction. Stateless and thread-safe, so callers can
/// run one instance per feed; the id indexes are the only state and live for a single call.
///
/// Row-level problems — a bad cell, a dangling reference, a duplicate key — mark their row as
/// skipped rather than rejecting the archive while the total stays within the caller's tolerance
/// ({@link #validate(Path, int)}); {@link StaticValidationReport#skippedLines()} then hands the line
/// numbers to {@link GtfsStaticArchiveReader}, so the load drops exactly the rows validation
/// counted. A skipped dimension row is deliberately not registered in the id indexes: rows
/// referencing it fail their foreign-key check and are skipped in turn, which is what the load does
/// too, so both stages agree on the skip set by construction. File-level problems (a missing file or
/// column, an unreadable CSV) and decreasing stop sequences always reject the archive.
///
/// Every finding carries a type string — the YAVI message key for row-validator violations, a
/// {@link ValidationTypes} constant for the inline checks — and a {@link ValidationSeverity}.
/// Advisory findings such as coordinates outside Europe are recorded as {@link
/// ValidationSeverity#WARNING} samples: they surface in the report without affecting validity.
public final class GtfsStaticArchiveValidator {

    /// Bounding box for Europe: roughly 34°N to 72°N latitude, 25°W to 45°E longitude.
    /// Covers Iceland, Svalbard, the Azores and the European part of Russia/Turkey.
    private static final double EUROPE_MIN_LAT = 34.0;

    private static final double EUROPE_MAX_LAT = 72.0;

    private static final double EUROPE_MIN_LON = -25.0;

    private static final double EUROPE_MAX_LON = 45.0;

    private final int maxTrackedTrips;

    private final int maxTrackedIds;

    /// Uses the default caps for per-trip and per-id tracking.
    public GtfsStaticArchiveValidator() {
        this(StopSequenceCheck.DEFAULT_MAX_TRACKED_TRIPS, HashedIdIndex.DEFAULT_MAX_TRACKED_IDS);
    }

    /// @param maxTrackedTrips upper bound on distinct trips tracked when a file turns out not to be
    /// grouped; beyond it stop-sequence checking continues for tracked trips only and the file is
    /// reported as not fully checked
    /// @param maxTrackedIds upper bound on ids held per index (stops, routes, trips, services) before
    /// referential and duplicate checks stop being reliable and the affected files are reported
    /// as not fully checked
    public GtfsStaticArchiveValidator(int maxTrackedTrips, int maxTrackedIds) {
        this.maxTrackedTrips = maxTrackedTrips;
        this.maxTrackedIds = maxTrackedIds;
    }

    /// Validates one archive, strictly: any violation rejects it.
    ///
    /// @param archive staged GTFS zip on local disk
    /// @return bounded per-file outcome; violation details are capped, counts are not
    /// @throws IOException if the archive cannot be opened or read
    public StaticValidationReport validate(Path archive) throws IOException {
        return validate(archive, 0);
    }

    /// Validates one archive, tolerating up to {@code maxSkippedRows} bad rows.
    ///
    /// @param archive staged GTFS zip on local disk
    /// @param maxSkippedRows how many skipped rows still accept the archive; 0 is strict
    /// @return bounded per-file outcome; violation details are capped, counts are not
    /// @throws IOException if the archive cannot be opened or read
    public StaticValidationReport validate(Path archive, int maxSkippedRows) throws IOException {
        if (maxSkippedRows < 0) {
            throw new IllegalArgumentException("maxSkippedRows must not be negative: " + maxSkippedRows);
        }
        var outcomes = new EnumMap<GtfsStaticFile, FileAccumulator>(GtfsStaticFile.class);
        for (var file : GtfsStaticFile.values()) {
            outcomes.put(file, new FileAccumulator(maxSkippedRows));
        }

        var ids = new ReferencedIds(maxTrackedIds);
        var rowsChecked = 0L;

        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            for (var file : GtfsStaticFile.values()) {
                rowsChecked += switch (file.kind()) {
                    case DIMENSION -> validateDimension(zip, file, outcomes.get(file), ids);
                    case STOP_TIMES -> validateStopTimes(zip, file, outcomes.get(file), ids);
                    case SERVICE -> readServiceIds(zip, file, outcomes.get(file), ids);
                };
            }
            validateServiceCoverage(outcomes, ids);
        }

        if (ids.anyTruncated()) {
            // An id that was not tracked would read as "absent" and could fabricate a referential
            // violation, so files whose checks depend on the indexes are reported as not fully
            // checked rather than validated against a partial index.
            outcomes.forEach((file, outcome) -> {
                if (file.idDependent()) {
                    outcome.complete = false;
                }
            });
        }

        return StaticValidationReport.of(toReportKeyed(outcomes), rowsChecked, maxSkippedRows);
    }

    /// Reports are keyed by file name, which is what callers and logs speak in.
    private static Map<String, FileAccumulator> toReportKeyed(EnumMap<GtfsStaticFile, FileAccumulator> outcomes) {
        var keyed = new TreeMap<String, FileAccumulator>();
        outcomes.forEach((file, outcome) -> keyed.put(file.fileName(), outcome));
        return keyed;
    }

    private long validateDimension(ZipFile zip, GtfsStaticFile file, FileAccumulator outcome, ReferencedIds ids)
            throws IOException {
        var entry = findEntry(zip, file);
        if (entry == null) {
            outcome.add(
                    file,
                    0,
                    ValidationTypes.MISSING_FILE,
                    "required file \"" + file.fileName() + "\" is missing from the archive");
            return 0;
        }
        outcome.present = true;

        long rows = 0;
        try (var records = open(zip, entry);
                var iterator = records.iterator()) {
            if (!iterator.hasNext()) {
                // Header unobservable without a data row; either way the file carries no payload.
                outcome.add(
                        file,
                        1,
                        ValidationTypes.EMPTY_FILE,
                        "file \"" + file.fileName() + "\" is empty or has no header");
                return 0;
            }
            var first = iterator.next();
            var columns = GtfsStaticColumns.of(file, first.getHeader());
            if (!checkHeader(columns, outcome)) {
                return 0;
            }
            validateDimensionRow(columns, first, outcome, ids);
            rows++;
            while (iterator.hasNext()) {
                validateDimensionRow(columns, iterator.next(), outcome, ids);
                rows++;
            }
        } catch (CsvParseException e) {
            // Mirrors gtfs-validator csv_parsing_failed / invalid_row_length: the file stops here,
            // the remaining files still validate.
            outcome.add(
                    file,
                    0,
                    ValidationTypes.CSV_PARSE_ERROR,
                    "CSV parsing failed in \"" + file.fileName() + "\": " + e.getMessage());
        }
        outcome.rows = rows;
        return rows;
    }

    private void validateDimensionRow(
            GtfsStaticColumns columns, NamedCsvRecord record, FileAccumulator outcome, ReferencedIds ids) {
        var line = record.getStartingLineNumber();
        switch (columns.file()) {
            case AGENCY ->
                skipIfInvalid(
                        outcome, AGENCY, line, GtfsStaticValidators.AGENCY.validate(AgencyRow.from(record, columns)));
            case STOPS -> {
                var row = StopRow.from(record, columns);
                if (skipIfInvalid(outcome, STOPS, line, GtfsStaticValidators.STOP.validate(row))) {
                    // A skipped stop is not registered, so rows referencing it fail their foreign-key
                    // check and are skipped in turn — exactly what the load will drop.
                    return;
                }
                warnIfOutsideEurope(outcome, line, row);
                if (registerPrimaryKey(outcome, STOPS, line, "stop_id", row.stopId(), ids.stops)) {
                    outcome.skipRow(line);
                }
            }
            case ROUTES -> {
                var row = RouteRow.from(record, columns);
                if (skipIfInvalid(outcome, ROUTES, line, GtfsStaticValidators.ROUTE.validate(row))) {
                    return;
                }
                if (registerPrimaryKey(outcome, ROUTES, line, "route_id", row.routeId(), ids.routes)) {
                    outcome.skipRow(line);
                }
            }
            case TRIPS -> {
                var row = TripRow.from(record, columns);
                if (skipIfInvalid(outcome, TRIPS, line, GtfsStaticValidators.TRIP.validate(row))) {
                    return;
                }
                if (registerPrimaryKey(outcome, TRIPS, line, "trip_id", row.tripId(), ids.trips)) {
                    outcome.skipRow(line);
                    return;
                }
                if (row.routeId() != null && !ids.routes.truncated() && !ids.routes.contains(row.routeId())) {
                    // routes.txt is streamed before trips.txt, so this reference is exact.
                    outcome.addRow(
                            TRIPS,
                            line,
                            "route_id",
                            ValidationTypes.FOREIGN_KEY,
                            "foreign key violation: route_id \"" + row.routeId() + "\" not found in routes.txt");
                    outcome.skipRow(line);
                }
            }
            // Reachable only if a non-dimension file is routed here, which the kind switch prevents.
            case STOP_TIMES, CALENDAR, CALENDAR_DATES ->
                throw new IllegalStateException("not a dimension file: " + columns.file());
        }
    }

    /// Records an advisory warning when a stop's coordinates fall outside the European bounding
    /// box. The row is still accepted: feeds outside Europe are legitimate, and the warning only
    /// surfaces in the validation report for the operator to review.
    private static void warnIfOutsideEurope(FileAccumulator outcome, long line, StopRow row) {
        if (row.stopLat() == null || row.stopLon() == null) {
            return;
        }
        try {
            var lat = Double.parseDouble(row.stopLat());
            var lon = Double.parseDouble(row.stopLon());
            if (lat < EUROPE_MIN_LAT || lat > EUROPE_MAX_LAT || lon < EUROPE_MIN_LON || lon > EUROPE_MAX_LON) {
                outcome.addWarning(
                        STOPS,
                        line,
                        "stop_lat,stop_lon",
                        ValidationTypes.OUTSIDE_EUROPE,
                        "stop \"" + row.stopId() + "\" has coordinates outside Europe (lat=" + lat + ", lon=" + lon
                                + ")");
            }
        } catch (NumberFormatException _) {
            // Malformed values are already reported by the row validator.
        }
    }

    private long validateStopTimes(ZipFile zip, GtfsStaticFile file, FileAccumulator outcome, ReferencedIds ids)
            throws IOException {
        var entry = findEntry(zip, file);
        if (entry == null) {
            outcome.add(
                    file,
                    0,
                    ValidationTypes.MISSING_FILE,
                    "required file \"" + file.fileName() + "\" is missing from the archive");
            return 0;
        }
        outcome.present = true;

        long rows = 0;
        var sequence = new StopSequenceCheck(maxTrackedTrips);
        try (var records = open(zip, entry);
                var iterator = records.iterator()) {
            if (!iterator.hasNext()) {
                outcome.add(
                        file,
                        1,
                        ValidationTypes.EMPTY_FILE,
                        "file \"" + file.fileName() + "\" is empty or has no header");
                return 0;
            }
            var first = iterator.next();
            var columns = GtfsStaticColumns.of(file, first.getHeader());
            if (!checkHeader(columns, outcome)) {
                return 0;
            }
            validateStopTimeRow(columns, first, outcome, ids, sequence);
            rows++;
            while (iterator.hasNext()) {
                validateStopTimeRow(columns, iterator.next(), outcome, ids, sequence);
                rows++;
            }
        } catch (CsvParseException e) {
            outcome.add(
                    file,
                    0,
                    ValidationTypes.CSV_PARSE_ERROR,
                    "CSV parsing failed in \"" + file.fileName() + "\": " + e.getMessage());
        }
        outcome.complete &= sequence.complete();
        outcome.rows = rows;
        return rows;
    }

    private void validateStopTimeRow(
            GtfsStaticColumns columns,
            NamedCsvRecord record,
            FileAccumulator outcome,
            ReferencedIds ids,
            StopSequenceCheck sequence) {
        var line = record.getStartingLineNumber();
        var row = StopTimeRow.from(record, columns);
        if (skipIfInvalid(outcome, STOP_TIMES, line, GtfsStaticValidators.STOP_TIME.validate(row))) {
            return;
        }
        if (row.tripId() != null && !ids.trips.truncated() && !ids.trips.contains(row.tripId())) {
            outcome.addRow(
                    STOP_TIMES,
                    line,
                    "trip_id",
                    ValidationTypes.FOREIGN_KEY,
                    "foreign key violation: trip_id \"" + row.tripId() + "\" not found in trips.txt");
            outcome.skipRow(line);
            return;
        }
        if (row.stopId() != null && !ids.stops.truncated() && !ids.stops.contains(row.stopId())) {
            outcome.addRow(
                    STOP_TIMES,
                    line,
                    "stop_id",
                    ValidationTypes.FOREIGN_KEY,
                    "foreign key violation: stop_id \"" + row.stopId() + "\" not found in stops.txt");
            outcome.skipRow(line);
            return;
        }
        // Mirrors gtfs-validator decreasing_or_equal on stop_sequence: a decreasing sequence within a
        // trip is an error. Unlike row-level problems it stays fatal — which row of the trip is wrong
        // is ambiguous — and only rows that will load reach the tracker, so it never holds a row the
        // load drops.
        if (row.tripId() == null || row.stopSequence() == null) {
            return;
        }
        try {
            if (sequence.outOfOrder(row.tripId(), Long.parseLong(row.stopSequence()))) {
                outcome.add(
                        STOP_TIMES,
                        line,
                        "stop_sequence",
                        ValidationTypes.STOP_SEQUENCE_DECREASING,
                        "stop_sequence decreases within trip \"" + row.tripId() + "\"");
            }
        } catch (NumberFormatException _) {
            // Malformed values are already reported by the row validator.
        }
    }

    private void validateServiceCoverage(Map<GtfsStaticFile, FileAccumulator> outcomes, ReferencedIds ids) {
        if (!calendarFilePresent(outcomes)) {
            // Mirrors gtfs-validator missing_calendar_and_calendar_date_files.
            outcomes.get(GtfsStaticFile.CALENDAR)
                    .add(
                            GtfsStaticFile.CALENDAR,
                            0,
                            ValidationTypes.MISSING_CALENDAR,
                            "at least one of calendar.txt or calendar_dates.txt must be present");
            return;
        }
        if (ids.trips.size() > 0 && ids.services.size() == 0) {
            // Trips reference service ids that no calendar file defines.
            outcomes.get(GtfsStaticFile.CALENDAR)
                    .add(
                            GtfsStaticFile.CALENDAR,
                            0,
                            "service_id",
                            ValidationTypes.NO_SERVICE_IDS,
                            "no service_id values found in calendar files");
        }
    }

    private static boolean calendarFilePresent(Map<GtfsStaticFile, FileAccumulator> outcomes) {
        return outcomes.get(GtfsStaticFile.CALENDAR).present || outcomes.get(GtfsStaticFile.CALENDAR_DATES).present;
    }

    private long readServiceIds(ZipFile zip, GtfsStaticFile file, FileAccumulator outcome, ReferencedIds ids)
            throws IOException {
        var entry = findEntry(zip, file);
        if (entry == null) {
            return 0;
        }
        outcome.present = true;
        long rows = 0;
        try (var records = open(zip, entry);
                var iterator = records.iterator()) {
            if (!iterator.hasNext()) {
                // An empty optional calendar file is not an error on its own: the pair check decides.
                return 0;
            }
            var first = iterator.next();
            var columns = GtfsStaticColumns.of(file, first.getHeader());
            if (!checkHeader(columns, outcome)) {
                return 0;
            }
            addServiceId(columns, first, ids);
            rows++;
            while (iterator.hasNext()) {
                addServiceId(columns, iterator.next(), ids);
                rows++;
            }
        } catch (CsvParseException e) {
            outcome.add(
                    file,
                    0,
                    ValidationTypes.CSV_PARSE_ERROR,
                    "CSV parsing failed in \"" + file.fileName() + "\": " + e.getMessage());
        }
        outcome.rows = rows;
        return rows;
    }

    private static void addServiceId(GtfsStaticColumns columns, NamedCsvRecord record, ReferencedIds ids) {
        var serviceId = columns.value(record, "service_id");
        if (serviceId != null) {
            // A service_id may legitimately appear in both calendar files, so a repeat is not a
            // duplicate-key violation; the index only answers later "was it seen" questions.
            ids.services.add(serviceId);
        }
    }

    private ZipEntry findEntry(ZipFile zip, GtfsStaticFile file) {
        return GtfsStaticEntries.find(zip, file);
    }

    private CsvReader<NamedCsvRecord> open(ZipFile zip, ZipEntry entry) throws IOException {
        return GtfsStaticEntries.open(zip, entry);
    }

    private boolean checkHeader(GtfsStaticColumns columns, FileAccumulator outcome) {
        var names = columns.names();
        var missing = new ArrayList<String>();
        for (var required : columns.file().requiredColumns()) {
            if (!names.contains(required)) {
                missing.add(required);
            }
        }
        if (!missing.isEmpty()) {
            // Mirrors gtfs-validator missing_required_column.
            outcome.add(
                    columns.file(),
                    1,
                    String.join(",", missing),
                    ValidationTypes.MISSING_COLUMN,
                    "missing required columns in \"" + columns.file().fileName() + "\": " + missing);
            return false;
        }
        var seen = new HashSet<String>();
        for (var name : names) {
            if (!seen.add(name)) {
                // Mirrors gtfs-validator duplicated_column.
                outcome.add(
                        columns.file(),
                        1,
                        name,
                        ValidationTypes.DUPLICATED_COLUMN,
                        "duplicated column \"" + name + "\" in header");
            }
            if (name.isBlank()) {
                // Mirrors gtfs-validator empty_column_name.
                outcome.add(columns.file(), 1, name, ValidationTypes.EMPTY_COLUMN_NAME, "empty column name in header");
            }
        }
        return true;
    }

    /// Reports a row's violations and marks the row skipped when it has any. Each YAVI violation
    /// carries its message key as the finding type, so the console can filter by rule.
    ///
    /// @return true when the row was marked skipped, so the caller must not process it further
    private static boolean skipIfInvalid(
            FileAccumulator outcome, GtfsStaticFile file, long line, List<ConstraintViolation> violations) {
        for (var violation : violations) {
            outcome.addRow(file, line, violation.name(), violation.messageKey(), violation.message());
        }
        if (violations.isEmpty()) {
            return false;
        }
        outcome.skipRow(line);
        return true;
    }

    /// Registers a dimension row's primary key.
    ///
    /// @return true when the id was already present, making this row a duplicate that is skipped
    private static boolean registerPrimaryKey(
            FileAccumulator outcome, GtfsStaticFile file, long line, String field, String id, HashedIdIndex index) {
        if (id == null) {
            // A missing id is the row validator's problem, not something the index can resolve.
            return false;
        }
        if (index.add(id) == HashedIdIndex.IdSlot.PRESENT) {
            outcome.addRow(
                    file,
                    line,
                    field,
                    ValidationTypes.DUPLICATE_KEY,
                    "duplicate key: " + field + " \"" + id + "\" appears more than once");
            return true;
        }
        return false;
    }

    /// Ids collected from the dimension pass, used for referential checks in later files.
    private static final class ReferencedIds {
        final HashedIdIndex stops;

        final HashedIdIndex routes;

        final HashedIdIndex trips;

        final HashedIdIndex services;

        ReferencedIds(int maxTrackedIds) {
            this.stops = new HashedIdIndex(maxTrackedIds);
            this.routes = new HashedIdIndex(maxTrackedIds);
            this.trips = new HashedIdIndex(maxTrackedIds);
            this.services = new HashedIdIndex(maxTrackedIds);
        }

        /// Whether any index hit its entry limit, making referential checks incomplete.
        boolean anyTruncated() {
            return stops.truncated() || routes.truncated() || trips.truncated() || services.truncated();
        }
    }
}
