package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.data.provider.AbstractBackEndDataProvider;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.SortDirection;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.TripRow;

/// Lazy server-side data provider for the live trip table.
///
/// The grid asks for one page at a time, so only the visible trips are held in memory. Trips are
/// identified by their {@code trip_update_id}, which stays stable across polls even though every
/// field of the row (the feed timestamp, the last-seen time) changes. That lets a poll refresh the
/// rows without dropping the open trip detail panel.
final class LiveUpdatesDataProvider extends AbstractBackEndDataProvider<TripRow, Void> {

    /// How long a total is reused before it is counted again. The count is the expensive half of a
    /// filtered page at millions of live trips, and it only changes as trips arrive and expire, so
    /// a poll reuses it and a few minutes of drift in a scrollbar is worth one query less per poll.
    private static final long COUNT_TTL_NANOS = TimeUnit.MINUTES.toNanos(2);

    private final LiveTripSource source;
    private final String defaultSort;
    private final SortDirection defaultDirection;
    private final Function<String, String> errorMessage;

    private String feedId;
    private String search;
    private String agency;
    private String route;
    private Integer routeType;
    private String lastError;
    private CountKey countKey;
    private long total = -1;
    private long countedAt;

    LiveUpdatesDataProvider(
            LiveTripSource source,
            String defaultSort,
            SortDirection defaultDirection,
            Function<String, String> errorMessage) {
        this.source = source;
        this.defaultSort = defaultSort;
        this.defaultDirection = defaultDirection;
        this.errorMessage = errorMessage;
    }

    /// Applies a feed filter; returns whether it changed.
    boolean setFeedId(String value) {
        var normalized = normalize(value);
        if (Objects.equals(feedId, normalized)) {
            return false;
        }
        feedId = normalized;
        invalidate();
        return true;
    }

    /// Applies an agency filter; returns whether it changed.
    boolean setAgency(String value) {
        var normalized = normalize(value);
        if (Objects.equals(agency, normalized)) {
            return false;
        }
        agency = normalized;
        invalidate();
        return true;
    }

    /// Applies a route-id filter; returns whether it changed.
    boolean setRoute(String value) {
        var normalized = normalize(value);
        if (Objects.equals(route, normalized)) {
            return false;
        }
        route = normalized;
        invalidate();
        return true;
    }

    /// Applies a GTFS route-type filter; returns whether it changed.
    boolean setRouteType(Integer value) {
        if (Objects.equals(routeType, value)) {
            return false;
        }
        routeType = value;
        invalidate();
        return true;
    }

    /// Applies a search term over entity, trip and route ids; returns whether it changed.
    boolean setSearch(String value) {
        var term = value == null ? "" : value.strip();
        var normalized = term.length() >= 3 ? term : null;
        if (Objects.equals(search, normalized)) {
            return false;
        }
        search = normalized;
        invalidate();
        return true;
    }

    /// Drops the cached count, so a changed filter combination is counted again.
    void invalidate() {
        countKey = null;
        total = -1;
        countedAt = 0;
    }

    @Override
    public Object getId(TripRow item) {
        return item.tripUpdateId();
    }

    @Override
    protected Stream<TripRow> fetchFromBackEnd(Query<TripRow, Void> query) {
        try {
            // The row page never counts: the total belongs to the size query, so a filter change
            // costs one count instead of one per query and a poll costs none at all.
            var result = source.tripUpdates(pageQuery(query, query.getOffset(), Math.max(query.getLimit(), 1)), false);
            lastError = null;
            return result.items().stream();
        } catch (DataAccessException e) {
            report(e);
            return Stream.empty();
        }
    }

    /// Counts with a one-row page and reads its total, so the grid never transfers a full page just
    /// to display the scrollbar.
    ///
    /// The total is reused across polls and only re-counted when the filters change or after
    /// {@link #COUNT_TTL_NANOS}, because an exact count over millions of live trips is the costly
    /// half of the query and moves slowly.
    @Override
    protected int sizeInBackEnd(Query<TripRow, Void> query) {
        var key = countKey(query);
        var expired = countedAt == 0 || System.nanoTime() - countedAt > COUNT_TTL_NANOS;
        if (total < 0 || !key.equals(countKey) || expired) {
            try {
                var oneRow = source.tripUpdates(pageQuery(query, 0, 1), true);
                total = oneRow.total();
                countKey = key;
                countedAt = System.nanoTime();
                lastError = null;
            } catch (DataAccessException e) {
                report(e);
                return 0;
            }
        }
        return (int) Math.min(total, Integer.MAX_VALUE);
    }

    private PageQuery pageQuery(Query<TripRow, Void> query, long offset, int size) {
        var order = query.getSortOrders().stream().findFirst().orElse(null);
        var sort = order == null ? defaultSort : order.getSorted();
        var descending = order == null
                ? defaultDirection == SortDirection.DESCENDING
                : order.getDirection() == SortDirection.DESCENDING;

        return new PageQuery(
                feedId,
                search == null ? "" : search,
                agency,
                route,
                routeType,
                null,
                null,
                null,
                (int) (offset / size),
                size,
                sort,
                descending);
    }

    private CountKey countKey(Query<TripRow, Void> query) {
        var page = pageQuery(query, 0, 1);
        return new CountKey(
                page.feedId(),
                page.search(),
                page.agency(),
                page.route(),
                page.routeType(),
                page.sort(),
                page.descending());
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private void report(DataAccessException e) {
        // Polling views would otherwise repeat the same notification every interval.
        var message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (!message.equals(lastError)) {
            lastError = message;
            Notification.show(errorMessage.apply(message), 5000, Notification.Position.BOTTOM_END);
        }
    }

    private record CountKey(
            String feedId,
            String search,
            String agency,
            String route,
            Integer routeType,
            String sort,
            boolean descending) {}
}
