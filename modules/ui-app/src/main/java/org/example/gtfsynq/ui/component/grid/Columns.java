package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.badge.Badge;
import com.vaadin.flow.component.badge.BadgeVariant;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.Grid.Column;
import com.vaadin.flow.component.grid.HeaderRow;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import io.github.dr0idbot.vlucide.LucideIcon;
import java.time.Duration;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.Route;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.example.gtfsynq.shared.protocol.query.Stop;
import org.example.gtfsynq.shared.protocol.query.StopCluster;
import org.example.gtfsynq.shared.protocol.query.Trip;
import org.example.gtfsynq.shared.protocol.query.ValidationSample;
import org.example.gtfsynq.ui.component.UiComponents;
import org.example.gtfsynq.ui.data.StationBoardRow;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.TripRow;
import org.example.gtfsynq.ui.format.TripStatus;
import org.example.gtfsynq.ui.format.UiFormat;
import org.example.gtfsynq.ui.support.Translations;

/// Column definitions for the console tables.
///
/// Column keys double as the backend sort keys, so they must match the sort maps in
/// {@code GtfsQueryRepository}. Headers are translated through the grid, so they follow the locale
/// of the view that built it. Columns are sized to their content by the grids that host them, so no
/// widths are set here.
public final class Columns {

    private Columns() {}

    public static void feeds(Grid<StaticFeed> grid) {
        grid.addColumn(feed -> UiFormat.text(feed.getFeedId()))
                .setHeader(grid.getTranslation("column.feed"))
                .setKey("feedId")
                .setSortProperty("feedId")
                .setSortable(true);
        grid.addColumn(feed -> UiFormat.country(feed.hasCountry() ? feed.getCountry() : null))
                .setHeader(grid.getTranslation("column.country"))
                .setKey("country")
                .setSortProperty("country")
                .setSortable(true);
        grid.addColumn(feed ->
                        Translations.of(grid, "feed.kind." + (feed.getKind().isEmpty() ? "static" : feed.getKind())))
                .setHeader(grid.getTranslation("column.kind"))
                .setKey("kind")
                .setSortProperty("kind")
                .setSortable(true);
        grid.addComponentColumn(feed -> UiComponents.pollStatus(grid, feed))
                .setHeader(grid.getTranslation("column.pollStatus"))
                .setKey("pollStatus")
                .setSortProperty("pollStatus")
                .setSortable(true);
        grid.addComponentColumn(feed -> UiComponents.ingestionStatus(grid, feed))
                .setHeader(grid.getTranslation("column.ingestion"))
                .setKey("ingestion");
        grid.addColumn(feed -> UiFormat.shortHash(feed.getSha256())).setHeader(grid.getTranslation("column.sha256"));
        grid.addColumn(feed -> UiFormat.bytes(feed.getSizeBytes()))
                .setHeader(grid.getTranslation("column.size"))
                .setKey("size")
                .setSortProperty("size")
                .setSortable(true);
        grid.addComponentColumn(feed -> UiComponents.truncated(feed.getObjectKey(), UiComponents.OBJECT_KEY_WIDTH))
                .setHeader(grid.getTranslation("column.objectKey"));
        grid.addComponentColumn(feed -> UiComponents.etag(feed.hasObjectEtag() ? feed.getObjectEtag() : null))
                .setHeader(grid.getTranslation("column.objectEtag"));
        grid.addComponentColumn(UiComponents::sourceLink).setHeader(grid.getTranslation("column.source"));
        grid.addComponentColumn(feed -> UiComponents.etag(feed.hasSourceEtag() ? feed.getSourceEtag() : null))
                .setHeader(grid.getTranslation("column.sourceEtag"));
        grid.addColumn(feed -> UiFormat.text(feed.hasSourceLastModified() ? feed.getSourceLastModified() : null))
                .setHeader(grid.getTranslation("column.sourceLastModified"));
        grid.addColumn(feed -> UiFormat.dateTime(feed.getIngestedAt()))
                .setHeader(grid.getTranslation("column.ingested"))
                .setKey("ingestedAt")
                .setSortProperty("ingestedAt")
                .setSortable(true);
        grid.addColumn(feed -> UiFormat.dateTime(feed.getLoadedAt()))
                .setHeader(grid.getTranslation("column.loaded"))
                .setKey("loadedAt")
                .setSortProperty("loadedAt")
                .setSortable(true);
    }

    public static void routes(Grid<Route> grid) {
        grid.addColumn(Route::getFeedId).setHeader(grid.getTranslation("column.feed"));
        grid.addComponentColumn(route -> label(route.getRouteId()))
                .setHeader(grid.getTranslation("column.routeId"))
                .setKey("routeId")
                .setSortProperty("routeId")
                .setSortable(true);
        grid.addColumn(route -> route.hasShortName() ? route.getShortName() : "")
                .setHeader(grid.getTranslation("column.shortName"))
                .setKey("shortName")
                .setSortProperty("shortName")
                .setSortable(true);
        grid.addColumn(route -> route.hasLongName() ? route.getLongName() : "")
                .setHeader(grid.getTranslation("column.longName"))
                .setKey("longName")
                .setSortProperty("longName")
                .setSortable(true);
        grid.addColumn(Route::getRouteType)
                .setHeader(grid.getTranslation("column.type"))
                .setKey("routeType")
                .setSortProperty("routeType")
                .setSortable(true);
        grid.addComponentColumn(UiComponents::routeColor).setHeader(grid.getTranslation("column.color"));
    }

    public static void stops(Grid<Stop> grid) {
        grid.addColumn(Stop::getFeedId).setHeader(grid.getTranslation("column.feed"));
        grid.addComponentColumn(stop -> label(stop.getStopId()))
                .setHeader(grid.getTranslation("column.stopId"))
                .setKey("stopId")
                .setSortProperty("stopId")
                .setSortable(true);
        grid.addColumn(Stop::getStopName)
                .setHeader(grid.getTranslation("column.name"))
                .setKey("stopName")
                .setSortProperty("stopName")
                .setSortable(true);
        grid.addColumn(stop -> stop.hasLat() ? UiFormat.coordinate(stop.getLat()) : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.latitude"));
        grid.addColumn(stop -> stop.hasLon() ? UiFormat.coordinate(stop.getLon()) : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.longitude"));
        grid.addColumn(stop -> stop.hasLocationType() ? String.valueOf(stop.getLocationType()) : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.locationType"))
                .setKey("locationType")
                .setSortProperty("locationType")
                .setSortable(true);
        grid.addColumn(stop -> stop.hasParentStation() ? stop.getParentStation() : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.parentStation"));
    }

    public static void stopClusters(Grid<StopCluster> grid) {
        grid.addColumn(StopCluster::getStopName)
                .setHeader(grid.getTranslation("column.name"))
                .setKey("stopName")
                .setSortProperty("stopName")
                .setSortable(true);
        grid.addColumn(StopCluster::getCanonicalFeed)
                .setHeader(grid.getTranslation("column.feed"))
                .setKey("canonicalFeed")
                .setSortProperty("canonicalFeed")
                .setSortable(true);
        grid.addComponentColumn(cluster -> label(cluster.getCanonicalStopId()))
                .setHeader(grid.getTranslation("column.stopId"))
                .setKey("canonicalStopId")
                .setSortProperty("canonicalStopId")
                .setSortable(true);
        grid.addColumn(cluster -> String.valueOf(cluster.getFeedCount()))
                .setHeader(grid.getTranslation("column.feeds"))
                .setKey("feedCount")
                .setSortProperty("feedCount")
                .setSortable(true);
        grid.addColumn(cluster -> String.valueOf(cluster.getMemberCount()))
                .setHeader(grid.getTranslation("column.members"))
                .setKey("memberCount")
                .setSortProperty("memberCount")
                .setSortable(true);
        grid.addColumn(cluster -> cluster.hasLat() ? UiFormat.coordinate(cluster.getLat()) : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.latitude"));
        grid.addColumn(cluster -> cluster.hasLon() ? UiFormat.coordinate(cluster.getLon()) : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.longitude"));
    }

    /// The station board: one live prediction per row. The rows arrive ordered by event time, so
    /// no column is sortable; the keys name the columns for tests and part generators.
    public static void stationBoard(Grid<StationBoardRow> grid) {
        grid.addColumn(row -> UiFormat.time(row.eventTime()))
                .setHeader(grid.getTranslation("column.time"))
                .setKey("time");
        grid.addColumn(row -> countdownText(grid, row))
                .setHeader(grid.getTranslation("column.countdown"))
                .setKey("countdown")
                .setPartNameGenerator(row -> countdownPart(row.eventTime(), Instant.now()));
        grid.addColumn(StationBoardRow::line)
                .setHeader(grid.getTranslation("column.route"))
                .setKey("line");
        grid.addColumn(row -> UiFormat.text(row.destination()))
                .setHeader(grid.getTranslation("column.destination"))
                .setKey("destination");
        grid.addColumn(row -> UiFormat.text(row.agencyName()))
                .setHeader(grid.getTranslation("column.agency"))
                .setKey("agency");
        grid.addColumn(StationBoardRow::feedId)
                .setHeader(grid.getTranslation("column.feed"))
                .setKey("feed");
        grid.addColumn(row -> row.stopName() == null ? row.stopId() : row.stopName())
                .setHeader(grid.getTranslation("column.name"))
                .setKey("stop");
        grid.addComponentColumn(row -> delayCell(grid, row))
                .setHeader(grid.getTranslation("column.currentDelay"))
                .setKey("delay")
                .setPartNameGenerator(row -> delayPart(row.delaySeconds()));
    }

    public static void trips(Grid<Trip> grid) {
        grid.addColumn(Trip::getFeedId).setHeader(grid.getTranslation("column.feed"));
        grid.addComponentColumn(trip -> label(trip.getTripId()))
                .setHeader(grid.getTranslation("column.tripId"))
                .setKey("tripId")
                .setSortProperty("tripId")
                .setSortable(true);
        grid.addComponentColumn(trip -> label(trip.getRouteId()))
                .setHeader(grid.getTranslation("column.routeId"))
                .setKey("routeId")
                .setSortProperty("routeId")
                .setSortable(true);
        grid.addComponentColumn(trip -> label(trip.getServiceId()))
                .setHeader(grid.getTranslation("column.serviceId"))
                .setKey("serviceId")
                .setSortProperty("serviceId")
                .setSortable(true);
        grid.addColumn(trip -> trip.hasDirectionId() ? String.valueOf(trip.getDirectionId()) : UiFormat.NOT_AVAILABLE)
                .setHeader(grid.getTranslation("column.direction"));
    }

    /// Columns of the validation detail dialog: one row per retained sample of a feed's latest
    /// ingestion run. The message column carries the full text as a tooltip, since a validation
    /// message is often longer than the column is wide.
    public static void validationSamples(Grid<ValidationSample> grid) {
        grid.addColumn(sample -> UiFormat.text(sample.getFile()))
                .setHeader(grid.getTranslation("column.file"))
                .setKey("file");
        grid.addColumn(sample -> String.valueOf(sample.getLine()))
                .setHeader(grid.getTranslation("column.line"))
                .setKey("line");
        grid.addColumn(sample -> UiFormat.text(sample.getField()))
                .setHeader(grid.getTranslation("column.field"))
                .setKey("field");
        grid.addColumn(sample -> UiFormat.text(sample.getType()))
                .setHeader(grid.getTranslation("column.type"))
                .setKey("type");
        grid.addComponentColumn(sample -> severityBadge(grid, sample.getSeverity()))
                .setHeader(grid.getTranslation("column.severity"))
                .setKey("severity");
        grid.addColumn(sample -> UiFormat.text(sample.getMessage()))
                .setHeader(grid.getTranslation("column.message"))
                .setKey("message")
                .setTooltipGenerator(ValidationSample::getMessage);
    }

    /// Severity as a coloured badge: red for errors, orange for advisory warnings.
    private static Badge severityBadge(Grid<ValidationSample> grid, String severity) {
        var badge = new Badge(Translations.of(grid, "filter.validationSeverity." + severity));
        badge.addThemeVariants(BadgeVariant.SMALL);
        if ("WARNING".equals(severity)) {
            badge.addThemeVariants(BadgeVariant.WARNING);
        } else {
            badge.addThemeVariants(BadgeVariant.ERROR);
        }
        return badge;
    }

    /// Columns of the live trip table.
    ///
    /// The first column is the trip label: its static short name when the feed publishes one,
    /// falling back to the trip id. The stop timeline and map live in the detail pane that opens
    /// when a row is selected, so the table stays a scannable one-row-per-trip overview.
    public static void liveUpdates(Grid<TripRow> grid) {
        grid.addComponentColumn(trip -> label(trip.tripName()))
                .setHeader(grid.getTranslation("column.trip"))
                .setKey("tripId")
                .setSortProperty("tripId")
                .setSortable(true);

        grid.addColumn(trip -> UiFormat.text(trip.feedId()))
                .setHeader(grid.getTranslation("column.feed"))
                .setKey("feed");

        grid.addColumn(trip -> UiFormat.text(trip.agencyName()))
                .setHeader(grid.getTranslation("column.agency"))
                .setKey("agency");

        grid.addComponentColumn(trip -> label(trip.routeName()))
                .setHeader(grid.getTranslation("column.route"))
                .setKey("routeId")
                .setSortProperty("routeId")
                .setSortable(true);

        grid.addColumn(trip -> trip.routeType() == null ? "" : routeTypeLabel(grid, trip.routeType()))
                .setHeader(grid.getTranslation("column.routeType"))
                .setKey("routeType");

        grid.addColumn(trip -> UiFormat.text(trip.startDate()))
                .setHeader(grid.getTranslation("column.startDate"))
                .setKey("startDate");

        grid.addColumn(trip -> UiFormat.time(trip.startTime()))
                .setHeader(grid.getTranslation("column.startTime"))
                .setKey("startTime");

        // Derived from timestamps and the clock, so it cannot be sorted server-side.
        grid.addComponentColumn(trip -> tripStatus(grid, trip))
                .setHeader(grid.getTranslation("column.tripStatus"))
                .setKey("tripStatus");

        grid.addColumn(trip -> UiFormat.delay(trip.currentDelay()))
                .setHeader(grid.getTranslation("column.currentDelay"))
                .setKey("currentDelay")
                .setPartNameGenerator(trip -> delayPart(trip.currentDelay()));

        grid.addColumn(trip -> UiFormat.dateTime(trip.lastSeenAt()))
                .setHeader(grid.getTranslation("column.lastSeen"))
                .setKey("lastSeenAt")
                .setSortProperty("lastSeenAt")
                .setSortable(true);

        groupHeaderRow(grid);
    }

    /// Groups the live table's columns under a spanning header row. Groups must be contiguous:
    /// Vaadin joins adjacent header cells, so the column order defines the grouping.
    private static void groupHeaderRow(Grid<TripRow> grid) {
        var row = grid.prependHeaderRow();
        join(row, grid, "column.group.trip", "tripId", "feed", "agency", "routeId", "routeType");
        join(row, grid, "column.group.service", "startDate", "startTime");
        join(row, grid, "column.group.status", "tripStatus", "currentDelay", "lastSeenAt");
    }

    /// Translated GTFS route type for display. Extended route types have no label in the bundle and
    /// fall back to the numeric code. Cached because this runs once per row in the live grid.
    public static String routeTypeLabel(Component owner, int routeType) {
        return Filters.ROUTE_TYPES.contains(routeType)
                ? Translations.of(owner, "filter.routeType." + routeType)
                : String.valueOf(routeType);
    }

    private static void join(HeaderRow row, Grid<TripRow> grid, String groupKey, String... columnKeys) {
        Column<?>[] columns =
                java.util.Arrays.stream(columnKeys).map(grid::getColumnByKey).toArray(Column<?>[]::new);
        row.join(columns).setText(grid.getTranslation(groupKey));
    }

    /// Trip status as a badge; the hover title explains the statuses that are only inferred.
    /// Translations are cached — this runs once per visible row on every grid render.
    private static Badge tripStatus(Grid<TripRow> grid, TripRow trip) {
        var status = TripStatus.of(trip, Instant.now());
        var badge = new Badge(Translations.of(grid, status.labelKey()));
        badge.addThemeVariants(BadgeVariant.SMALL);
        switch (status) {
            case UNDERWAY -> badge.addThemeVariants(BadgeVariant.SUCCESS);
            case STALE -> badge.addThemeVariants(BadgeVariant.WARNING);
            case FINISHED -> badge.addThemeVariants(BadgeVariant.CONTRAST);
            case SCHEDULED -> {
                // The default colour: the trip has not started, so nothing is wrong or running.
            }
        }
        if (status.titleKey() != null) {
            badge.getElement().setAttribute("title", Translations.of(grid, status.titleKey()));
        }
        return badge;
    }

    /// Label cell that keeps the column narrow: long ids are shortened, with the full value available
    /// as a tooltip on hover.
    private static Span label(String value) {
        return label(value, value);
    }

    private static Span label(String value, String title) {
        var span = new Span(UiFormat.elideId(value));
        span.setTitle(UiFormat.text(title));
        return span;
    }

    /// Stop label, preferring the static schedule's stop name over the raw stop id.
    ///
    /// A stop time update only carries a stop id; the name is resolved from the static schedule
    /// and is absent when no static stop matches. The stop id stays available as the tooltip.
    public static String stopName(StopRow stop) {
        return stop.stopName() != null ? stop.stopName() : UiFormat.text(stop.id());
    }

    /// Part name that colors a delay: blue when early, green when on time, orange when late, and
    /// red with extra weight once the delay reaches five minutes. Shared with the trip timeline so
    /// both views read the same way.
    public static String delayPart(Integer seconds) {
        if (seconds == null) {
            return null;
        }
        if (seconds <= -60) {
            return "delay-early";
        }
        if (seconds >= 300) {
            return "delay-severe";
        }
        if (seconds >= 60) {
            return "delay-late";
        }
        return "delay-on-time";
    }

    /// Whole minutes from {@code now} until the board event, truncated toward zero; negative
    /// once the event has passed.
    private static long minutesUntil(Instant eventTime, Instant now) {
        return Duration.between(now, eventTime).toMinutes();
    }

    /// Delay cell for the station board: the formatted delay, plus a small backfill icon when
    /// the value was carried over from an earlier stop of the same trip rather than reported
    /// for this stop. The icon carries the tooltip; the delay colour comes from the cell's
    /// part name, which the grid applies through {@code delayPart}.
    private static Component delayCell(Grid<StationBoardRow> grid, StationBoardRow row) {
        var delay = new Span(UiFormat.delay(row.delaySeconds()));
        if (!row.delayBackfilled()) {
            return delay;
        }
        var icon = LucideIcon.CORNER_UP_LEFT.create();
        icon.getElement().setAttribute("title", grid.getTranslation("column.currentDelay.backfilled"));
        icon.addClassName("delay-backfilled-icon");
        var cell = new HorizontalLayout(delay, icon);
        cell.setPadding(false);
        cell.setSpacing(false);
        cell.setAlignItems(Alignment.CENTER);
        cell.getStyle().set("gap", "var(--vaadin-gap-xs)");
        return cell;
    }

    /// Countdown cell text: the translated "now" inside the last minute, otherwise the
    /// translated "in N minutes" pattern.
    private static String countdownText(Grid<StationBoardRow> grid, StationBoardRow row) {
        var minutes = minutesUntil(row.eventTime(), Instant.now());
        return minutes < 1
                ? grid.getTranslation("board.countdown.now")
                : grid.getTranslation("board.countdown.minutes", minutes);
    }

    /// Part name that colors a countdown by urgency: red with extra weight once the event is
    /// due, orange within five minutes, blue within a quarter hour, and the default text color
    /// beyond that. The stylesheet colors the parts, as it does the delay parts.
    public static String countdownPart(Instant eventTime, Instant now) {
        var minutes = minutesUntil(eventTime, now);
        if (minutes < 1) {
            return "countdown-now";
        }
        if (minutes <= 5) {
            return "countdown-soon";
        }
        if (minutes <= 15) {
            return "countdown-upcoming";
        }
        return null;
    }
}
