package org.example.gtfsynq.shared.validation;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class GtfsStaticArchiveValidatorTest {

    private static final String AGENCY = """
        agency_id,agency_name,agency_url,agency_timezone
        TA,Test Agency,https://example.com,Europe/Berlin
        """;

    private static final String STOPS = """
        stop_id,stop_name,stop_lat,stop_lon
        S1,Central,52.5,13.4
        """;

    private static final String ROUTES = """
        route_id,route_short_name,route_long_name,route_type
        R1,1,Line 1,3
        """;

    private static final String CALENDAR = """
        service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
        serviceA,1,1,1,1,1,0,0,20240101,20241231
        """;

    private static Path archive(String... files) throws Exception {
        var path = Files.createTempFile("gtfs-static-test-", ".zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var i = 0; i < files.length; i += 2) {
                out.putNextEntry(new ZipEntry(files[i]));
                out.write(files[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        path.toFile().deleteOnExit();
        return path;
    }

    /// A complete feed whose only varying part is {@code trips.txt} and {@code stop_times.txt}.
    private static String[] feed(String trips, String stopTimes) {
        return new String[] {
            "agency.txt", AGENCY,
            "stops.txt", STOPS,
            "routes.txt", ROUTES,
            "trips.txt", trips,
            "stop_times.txt", stopTimes,
            "calendar.txt", CALENDAR
        };
    }

    private static final String SINGLE_TRIP = """
        route_id,service_id,trip_id
        R1,serviceA,trip1
        """;

    private static final String TWO_TRIPS = """
        route_id,service_id,trip_id
        R1,serviceA,trip1
        R1,serviceA,trip2
        """;

    @Test
    void validArchivePasses() throws Exception {
        var path = archive(feed(SINGLE_TRIP, """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence
            trip1,08:00:00,08:00:00,S1,1
            trip1,08:05:00,08:05:00,S1,2
            """));
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).as(() -> report.toString()).isTrue();
        assertThat(report.rowsChecked()).isEqualTo(7);
        Files.deleteIfExists(path);
    }

    @Test
    void invalidRowsAndForeignKeysGate() throws Exception {
        var path = archive(
                "agency.txt", """
                agency_id,agency_name,agency_url,agency_timezone
                TA,,not-a-url,Nowhere/Invalid
                """, "stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon
                S1,Central,999,13.4
                S1,Duplicate,52.5,13.4
                """, "routes.txt", """
                route_id,route_short_name,route_type
                R1,,3
                """, "trips.txt", """
                route_id,service_id,trip_id
                MISSING,serviceA,trip1
                """, "stop_times.txt", """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,GHOST,2
                trip1,08:05:00,08:05:00,S1,1
                """);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        // agency name/url/timezone + lat range + route name + route FK + stop FK + the missing
        // calendar pair. The duplicate stop_id and the decreasing sequence no longer appear: the
        // first S1 row is skipped and never registered, so the second S1 row registers cleanly,
        // and skipped rows never reach the sequence tracker.
        assertThat(report.violations()).as(() -> report.toString()).isEqualTo(8);
        assertThat(report.skippedRows()).as(() -> report.toString()).isEqualTo(5);
        assertThat(report.files().get("stop_times.txt").violations()).isEqualTo(1);
        Files.deleteIfExists(path);
    }

    @Test
    void missingRequiredFileFails() throws Exception {
        var path = archive("agency.txt", AGENCY);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        assertThat(report.files().get("stops.txt").present()).isFalse();
        Files.deleteIfExists(path);
    }

    @Test
    void violationCapBoundsMemory() throws Exception {
        var stops = new StringBuilder("stop_id,stop_name,stop_lat,stop_lon\n");
        for (var i = 0; i < 250; i++) {
            stops.append("S").append(i).append(",Bad,999,13.4\n");
        }
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                stops.toString(),
                "routes.txt",
                ROUTES,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S0,1
                """,
                "calendar.txt",
                CALENDAR);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        var outcome = report.files().get("stops.txt");
        assertThat(outcome.violations()).isEqualTo(250);
        assertThat(outcome.samples().size()).isEqualTo(StaticValidationReport.MAX_VIOLATIONS_PER_FILE);
        assertThat(outcome.droppedViolations()).isEqualTo(250 - StaticValidationReport.MAX_VIOLATIONS_PER_FILE);
        Files.deleteIfExists(path);
    }

    @Test
    void quotedFieldsParse() throws Exception {
        // Escaped quotes fight the text-block delimiter, so this fixture stays a plain literal.
        var path = archive(
                "agency.txt",
                """
                agency_id,agency_name,agency_url,agency_timezone
                TA,"Test, Agency",https://example.com,Europe/Berlin
                """,
                "stops.txt",
                "stop_id,stop_name,stop_lat,stop_lon\nS1,\"Central \"\"Hub\"\"\",52.5,13.4\n",
                "routes.txt",
                ROUTES,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                """,
                "calendar.txt",
                CALENDAR);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).as(() -> report.toString()).isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void missingRequiredColumnIsReportedNotThrown() throws Exception {
        // route_type is required: the enumeration predicate must reject the absent cell rather than
        // throw, since YAVI accumulates violations instead of short-circuiting on notBlank.
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                STOPS,
                "routes.txt",
                """
                route_id,route_short_name
                R1,1
                """,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                """);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        var routes = report.files().get("routes.txt");
        assertThat(routes.violations() >= 1).as(() -> report.toString()).isTrue();
        assertThat(routes.samples().stream().anyMatch(v -> v.field().contains("route_type")))
                .as(() -> routes.samples().toString())
                .isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void blankEnumValueIsReportedNotThrown() throws Exception {
        // A present but empty route_type reaches both notBlank and the enumeration predicate.
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                STOPS,
                "routes.txt",
                """
                route_id,route_short_name,route_type
                R1,1,
                """,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                """);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        assertThat(report.files().get("routes.txt").violations() >= 1)
                .as(() -> report.toString())
                .isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void extendedRouteTypesAreAccepted() throws Exception {
        // HSL ships Hierarchical Vehicle Type codes: suburban rail and the bus/tram families.
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                STOPS,
                "routes.txt",
                """
                route_id,route_short_name,route_type
                R1,1,3
                R109,109,109
                R701,701,701
                R702,702,702
                R704,704,704
                R900,900,900
                """,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                """,
                "calendar.txt",
                CALENDAR);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).as(() -> report.toString()).isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void undefinedRouteTypeIsReported() throws Exception {
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                STOPS,
                "routes.txt",
                """
                route_id,route_short_name,route_type
                R1,1,9999
                """,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                """,
                "calendar.txt",
                CALENDAR);
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        var routes = report.files().get("routes.txt");
        assertThat(routes.samples().stream().anyMatch(v -> v.field().equals("route_type")))
                .as(() -> routes.samples().toString())
                .isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void interleavedDecreaseIsDetected() throws Exception {
        // trip1 appears in two non-contiguous runs; a single cursor would miss the decrease.
        var path = archive(feed(TWO_TRIPS, """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence
            trip1,08:00:00,08:00:00,S1,5
            trip2,09:00:00,09:00:00,S1,1
            trip1,08:30:00,08:30:00,S1,3
            """));
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).isFalse();
        var stopTimes = report.files().get("stop_times.txt");
        assertThat(stopTimes.samples().stream().anyMatch(v -> v.field().equals("stop_sequence") && v.line() == 4))
                .as(() -> report.toString())
                .isTrue();
        assertThat(stopTimes.complete()).isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void interleavedButIncreasingIsValid() throws Exception {
        // Escalating to per-trip tracking must not invent violations for out-of-order grouping.
        var path = archive(feed(TWO_TRIPS, """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence
            trip1,08:00:00,08:00:00,S1,1
            trip2,09:00:00,09:00:00,S1,1
            trip1,08:30:00,08:30:00,S1,2
            trip2,09:30:00,09:30:00,S1,2
            """));
        var report = new GtfsStaticArchiveValidator().validate(path);
        assertThat(report.valid()).as(() -> report.toString()).isTrue();
        assertThat(report.files().get("stop_times.txt").complete()).isTrue();
        Files.deleteIfExists(path);
    }

    @Test
    void trackingCapReportsIncompleteInsteadOfGrowing() throws Exception {
        var path = archive(feed(TWO_TRIPS, """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence
            trip1,08:00:00,08:00:00,S1,1
            trip2,09:00:00,09:00:00,S1,1
            trip1,08:30:00,08:30:00,S1,2
            """));
        var report = new GtfsStaticArchiveValidator(1, HashedIdIndex.DEFAULT_MAX_TRACKED_IDS).validate(path);
        assertThat(report.valid()).as(() -> report.toString()).isTrue();
        assertThat(report.files().get("stop_times.txt").complete()).isFalse();
        Files.deleteIfExists(path);
    }

    @Test
    void toleratedBadRowIsSkippedAndHandedOver() throws Exception {
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                """
                stop_id,stop_name,stop_lat,stop_lon
                S1,Central,52.5,13.4
                S2,Broken,999,13.4
                """,
                "routes.txt",
                ROUTES,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                """,
                "calendar.txt",
                CALENDAR);

        var tolerated = new GtfsStaticArchiveValidator().validate(path, 10);
        assertThat(tolerated.valid()).as(() -> tolerated.toString()).isTrue();
        assertThat(tolerated.skippedRows()).isEqualTo(1);
        // Header is line 1, so the bad row is line 3.
        assertThat(tolerated.skippedLines().get("stops.txt")).isEqualTo(Set.of(3L));
        // The message names the offending value, not just the field.
        assertThat(tolerated.files().get("stops.txt").samples().stream()
                        .anyMatch(v -> v.message().contains("999")))
                .as(() -> tolerated.toString())
                .isTrue();

        var strict = new GtfsStaticArchiveValidator().validate(path);
        assertThat(strict.valid()).isFalse();
        assertThat(strict.skippedRows()).isEqualTo(1);
        Files.deleteIfExists(path);
    }

    @Test
    void skippedDimensionRowCascadesToReferencingRows() throws Exception {
        var path = archive(
                "agency.txt",
                AGENCY,
                "stops.txt",
                """
                stop_id,stop_name,stop_lat,stop_lon
                S1,Central,52.5,13.4
                S2,Broken,999,13.4
                """,
                "routes.txt",
                ROUTES,
                "trips.txt",
                SINGLE_TRIP,
                "stop_times.txt",
                """
                trip_id,arrival_time,departure_time,stop_id,stop_sequence
                trip1,08:00:00,08:00:00,S1,1
                trip1,08:05:00,08:05:00,S2,2
                """,
                "calendar.txt",
                CALENDAR);

        var report = new GtfsStaticArchiveValidator().validate(path, 10);
        assertThat(report.valid()).as(() -> report.toString()).isTrue();
        // The bad stop and the stop_time referencing it are both skipped.
        assertThat(report.skippedRows()).isEqualTo(2);
        assertThat(report.skippedLines().get("stops.txt")).isEqualTo(Set.of(3L));
        assertThat(report.skippedLines().get("stop_times.txt")).isEqualTo(Set.of(3L));

        // One row of tolerance is not enough for the cascade.
        assertThat(new GtfsStaticArchiveValidator().validate(path, 1).valid()).isFalse();
        Files.deleteIfExists(path);
    }

    @Test
    void fileLevelProblemsStayFatalUnderTolerance() throws Exception {
        var path = archive("agency.txt", AGENCY);
        var report = new GtfsStaticArchiveValidator().validate(path, 100);
        assertThat(report.valid()).isFalse();
        assertThat(report.skippedRows()).isEqualTo(0);
        Files.deleteIfExists(path);
    }

    @Test
    void decreasingSequenceStaysFatalUnderTolerance() throws Exception {
        var path = archive(feed(SINGLE_TRIP, """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence
            trip1,08:00:00,08:00:00,S1,2
            trip1,08:05:00,08:05:00,S1,1
            """));
        var report = new GtfsStaticArchiveValidator().validate(path, 100);
        assertThat(report.valid()).isFalse();
        assertThat(report.skippedRows()).isEqualTo(0);
        Files.deleteIfExists(path);
    }

    @Test
    void rejectsANegativeTolerance() throws Exception {
        var path = archive(feed(SINGLE_TRIP, """
            trip_id,arrival_time,departure_time,stop_id,stop_sequence
            trip1,08:00:00,08:00:00,S1,1
            """));
        assertThatThrownBy(() -> new GtfsStaticArchiveValidator().validate(path, -1))
                .isInstanceOf(IllegalArgumentException.class);
        Files.deleteIfExists(path);
    }
}
