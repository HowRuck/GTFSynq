package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.example.gtfsynq.shared.validation.GtfsStaticArchiveReader.StaticRowSink;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.AgencyRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.CalendarDateRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.CalendarRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.RouteRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.StopTimeRow;
import org.example.gtfsynq.shared.validation.GtfsStaticRows.TripRow;
import org.junit.jupiter.api.Test;

class AgencyFilterSinkTest {

    /// Records every batch the filter forwards, per callback.
    private static final class RecordingSink implements StaticRowSink {
        final List<List<AgencyRow>> agencies = new ArrayList<>();
        final List<List<StopRow>> stops = new ArrayList<>();
        final List<List<RouteRow>> routes = new ArrayList<>();
        final List<List<TripRow>> trips = new ArrayList<>();
        final List<List<StopTimeRow>> stopTimes = new ArrayList<>();
        final List<List<CalendarRow>> calendars = new ArrayList<>();
        final List<List<CalendarDateRow>> calendarDates = new ArrayList<>();

        @Override
        public void onAgency(List<AgencyRow> rows) {
            agencies.add(rows);
        }

        @Override
        public void onStops(List<StopRow> rows) {
            stops.add(rows);
        }

        @Override
        public void onRoutes(List<RouteRow> rows) {
            routes.add(rows);
        }

        @Override
        public void onTrips(List<TripRow> rows) {
            trips.add(rows);
        }

        @Override
        public void onStopTimes(List<StopTimeRow> rows) {
            stopTimes.add(rows);
        }

        @Override
        public void onCalendar(List<CalendarRow> rows) {
            calendars.add(rows);
        }

        @Override
        public void onCalendarDates(List<CalendarDateRow> rows) {
            calendarDates.add(rows);
        }
    }

    @Test
    void filtersAlongTheReferenceChain() {
        var delegate = new RecordingSink();
        var sink = new AgencyFilterSink(delegate, Set.of("sl"));

        sink.onAgency(List.of(agency("sl"), agency("vt")));
        sink.onRoutes(List.of(route("r1", "sl"), route("r2", "vt")));
        sink.onTrips(List.of(trip("t1", "r1", "svc1"), trip("t2", "r2", "svc2")));
        sink.onStopTimes(List.of(stopTime("t1"), stopTime("t2")));
        sink.onCalendar(List.of(calendar("svc1"), calendar("svc2")));
        sink.onCalendarDates(List.of(calendarDate("svc1"), calendarDate("svc2")));
        sink.onStops(List.of(stop("s1"), stop("s2")));

        assertThat(delegate.agencies).isEqualTo(List.of(List.of(agency("sl"))));
        assertThat(delegate.routes).isEqualTo(List.of(List.of(route("r1", "sl"))));
        assertThat(delegate.trips).isEqualTo(List.of(List.of(trip("t1", "r1", "svc1"))));
        assertThat(delegate.stopTimes).isEqualTo(List.of(List.of(stopTime("t1"))));
        assertThat(delegate.calendars).isEqualTo(List.of(List.of(calendar("svc1"))));
        assertThat(delegate.calendarDates).isEqualTo(List.of(List.of(calendarDate("svc1"))));
        // Stops pass through untouched: usage is unknown when they stream by.
        assertThat(delegate.stops).isEqualTo(List.of(List.of(stop("s1"), stop("s2"))));
    }

    @Test
    void failsClosedOnReferencesThatCannotBeProven() {
        var delegate = new RecordingSink();
        var sink = new AgencyFilterSink(delegate, Set.of("sl"));

        // A route without an agency_id cannot be attributed to an allowlisted agency.
        sink.onRoutes(List.of(route("r1", null)));
        assertThat(delegate.routes.isEmpty())
                .as("a route without agency_id must be dropped")
                .isTrue();

        // A trip of a route that was never kept, and a stop time of an unknown trip.
        sink.onTrips(List.of(trip("t1", "r-unknown", "svc1")));
        sink.onStopTimes(List.of(stopTime("t-unknown")));
        assertThat(delegate.trips.isEmpty()).isTrue();
        assertThat(delegate.stopTimes.isEmpty()).isTrue();

        // Calendar rows of a service no kept trip referenced.
        sink.onCalendar(List.of(calendar("svc-unknown")));
        assertThat(delegate.calendars.isEmpty()).isTrue();
    }

    @Test
    void emptyBatchesAreNotForwarded() {
        var delegate = new RecordingSink();
        var sink = new AgencyFilterSink(delegate, Set.of("sl"));

        sink.onAgency(List.of(agency("vt")));
        sink.onStopTimes(List.of());

        assertThat(delegate.agencies.isEmpty())
                .as("a fully filtered batch must not reach the writer")
                .isTrue();
        assertThat(delegate.stopTimes.isEmpty()).isTrue();
    }

    private static AgencyRow agency(String id) {
        return new AgencyRow(id, "Agency " + id, null, null, null, null, null, null, null);
    }

    private static RouteRow route(String id, String agencyId) {
        return new RouteRow(id, null, null, "3", null, null, null, null, null, null, agencyId, null, null, null);
    }

    private static TripRow trip(String id, String routeId, String serviceId) {
        return new TripRow(routeId, serviceId, id, null, null, null, null, null, null, null, null, null, null);
    }

    private static StopTimeRow stopTime(String tripId) {
        return new StopTimeRow(
                tripId,
                "08:00:00",
                "08:01:00",
                "s1",
                "1",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private static CalendarRow calendar(String serviceId) {
        return new CalendarRow(serviceId, "1", "1", "1", "1", "1", "0", "0", "20260101", "20261231");
    }

    private static CalendarDateRow calendarDate(String serviceId) {
        return new CalendarDateRow(serviceId, "20260115", "1");
    }

    private static StopRow stop(String id) {
        return new StopRow(
                id, "Stop " + id, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }
}
