package org.example.gtfsynq.store.adapter.outbound.database;

import java.util.ArrayList;
import java.util.HashSet;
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

/// A {@link StaticRowSink} decorator that loads only the rows of an allowlisted set of
/// agencies, following the GTFS reference chain as the reader streams the archive in file
/// order (agency, stops, routes, trips, stop_times, calendar, calendar_dates):
///
/// - agency rows outside the allowlist are dropped;
/// - routes are kept when their {@code agency_id} is allowlisted, and their ids are remembered;
/// - trips are kept when their {@code route_id} was kept, remembering trip and service ids;
/// - stop_times are kept when their {@code trip_id} was kept — this is the large table, and
///   the reason the filter exists;
/// - calendar and calendar_dates are kept when their {@code service_id} was kept;
/// - stops pass through unchanged: the reader visits stops.txt before stop_times.txt, so
///   which stops are actually used is not known yet when they stream by. They are the small
///   dimension table; usage-filtering them would need a second pass over the archive.
///
/// Rows whose reference cannot be proven to belong to an allowlisted agency (a route without
/// an {@code agency_id}, a trip of an unknown route) are dropped — the filter fails closed,
/// because its purpose is to load less, not to guess. Empty batches are not forwarded.
///
/// The remembered id sets live only for one archive read: the trip set is the largest and
/// holds one entry per loaded trip, so the filter's memory footprint scales with the loaded
/// subset, not with the full archive.
///
/// State is per instance — create one per archive read, never share one across revisions.
public final class AgencyFilterSink implements StaticRowSink {

    private final StaticRowSink delegate;
    private final Set<String> agencyIds;
    private final Set<String> routeIds = new HashSet<>();
    private final Set<String> tripIds = new HashSet<>();
    private final Set<String> serviceIds = new HashSet<>();

    public AgencyFilterSink(StaticRowSink delegate, Set<String> agencyIds) {
        this.delegate = delegate;
        this.agencyIds = Set.copyOf(agencyIds);
    }

    @Override
    public void onAgency(List<AgencyRow> rows) {
        var kept = rows.stream()
                .filter(row -> agencyIds.contains(agencyKey(row.agencyId())))
                .toList();
        if (!kept.isEmpty()) {
            delegate.onAgency(kept);
        }
    }

    @Override
    public void onStops(List<StopRow> rows) {
        // Read before stop_times.txt: usage is not known yet. See the class javadoc.
        delegate.onStops(rows);
    }

    @Override
    public void onRoutes(List<RouteRow> rows) {
        var kept = new ArrayList<RouteRow>(rows.size());
        for (var row : rows) {
            if (agencyIds.contains(agencyKey(row.agencyId()))) {
                routeIds.add(row.routeId());
                kept.add(row);
            }
        }
        if (!kept.isEmpty()) {
            delegate.onRoutes(kept);
        }
    }

    @Override
    public void onTrips(List<TripRow> rows) {
        var kept = new ArrayList<TripRow>(rows.size());
        for (var row : rows) {
            if (routeIds.contains(row.routeId())) {
                tripIds.add(row.tripId());
                if (row.serviceId() != null) {
                    serviceIds.add(row.serviceId());
                }
                kept.add(row);
            }
        }
        if (!kept.isEmpty()) {
            delegate.onTrips(kept);
        }
    }

    @Override
    public void onStopTimes(List<StopTimeRow> rows) {
        var kept = rows.stream().filter(row -> tripIds.contains(row.tripId())).toList();
        if (!kept.isEmpty()) {
            delegate.onStopTimes(kept);
        }
    }

    @Override
    public void onCalendar(List<CalendarRow> rows) {
        var kept = rows.stream()
                .filter(row -> serviceIds.contains(row.serviceId()))
                .toList();
        if (!kept.isEmpty()) {
            delegate.onCalendar(kept);
        }
    }

    @Override
    public void onCalendarDates(List<CalendarDateRow> rows) {
        var kept = rows.stream()
                .filter(row -> serviceIds.contains(row.serviceId()))
                .toList();
        if (!kept.isEmpty()) {
            delegate.onCalendarDates(kept);
        }
    }

    /// The key an agency row is matched by: the writer stores a missing agency_id as the empty
    /// string, so the filter matches the same way.
    private static String agencyKey(String agencyId) {
        return agencyId == null ? "" : agencyId;
    }
}
