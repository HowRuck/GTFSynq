package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.data.provider.AbstractBackEndDataProvider;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Stream;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.TripRow;

/// Lazy server-side data provider for the live trip table.
///
/// Like {@link LazyGrid}, the fetch and size callbacks run on the request thread while the session
/// lock is held, so they answer from {@link AsyncPageCache} pages and never call the backend; the
/// page and count queries run on a background thread and refresh the provider through
/// {@code UI.access} when they land. Trips are identified by their {@code trip_update_id}, which
/// stays stable across polls even though every field of the row (the feed timestamp, the last-seen
/// time) changes. That lets a poll refresh the rows without dropping the open trip detail panel.
final class LiveUpdatesDataProvider extends AbstractBackEndDataProvider<TripRow, Void> {

    /// How long a total is reused before it is counted again. The count is the expensive half of a
    /// filtered page at millions of live trips, and it only changes as trips arrive and expire, so
    /// a poll reuses it and a few minutes of drift in a scrollbar is worth one query less per poll.
    private static final long COUNT_TTL_NANOS = TimeUnit.MINUTES.toNanos(2);

    /// A counted total with the moment it was counted, for the TTL check in {@link #sizeInBackEnd}.
    private record CountedTotal(long total, long countedAtNanos) {}

    private final LiveTripSource source;
    private final String defaultSort;
    private final SortDirection defaultDirection;
    private final Function<String, String> errorMessage;
    private final BooleanSupplier attached;

    private final AsyncPageCache<PageQuery, List<TripRow>> rows;
    private final AsyncPageCache<CountKey, CountedTotal> counts;
    private final ValueSignal<Boolean> loading = new ValueSignal<>(true);

    private String feedId;
    private String search;
    private String agency;
    private String route;
    private Integer routeType;
    private String lastError;
    private boolean rowsLoaded;

    /// @param executor where the page and count queries run; a test passes one that runs them on
    ///     the calling thread
    /// @param attached whether the grid is still attached, so a load that lands after a navigation
    ///     stays quiet instead of notifying on a view that is no longer shown
    LiveUpdatesDataProvider(
            LiveTripSource source,
            String defaultSort,
            SortDirection defaultDirection,
            Function<String, String> errorMessage,
            Executor executor,
            BooleanSupplier attached) {
        this.source = source;
        this.defaultSort = defaultSort;
        this.defaultDirection = defaultDirection;
        this.errorMessage = errorMessage;
        this.attached = attached;
        this.rows = new AsyncPageCache<>(key -> source.tripUpdates(key, false).items(), executor, this::rowsSettled);
        this.counts = new AsyncPageCache<>(this::count, executor, this::settled);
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

    /// Applies a GTFS route-type filter; {@code null} means all types. Returns whether it changed.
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

    /// Drops every cached row and count, so a changed filter combination starts over.
    void invalidate() {
        rows.invalidate();
        counts.invalidate();
        // A filter change blanks the grid, so the overlay covers it again until the first rows
        // land. The re-fetch has not started its load yet, so the signal is set directly instead
        // of read back from the caches.
        rowsLoaded = false;
        loading.set(true);
    }

    /// Marks the cached rows stale so a poll reloads them in the background without blanking the
    /// grid, and lets a failed count be retried; a count inside its TTL is still served as is.
    void markDirty() {
        rows.markDirty();
        counts.retryFailed();
    }

    /// Reloads the rows like a poll and recounts, for the user's explicit refresh button.
    void recount() {
        rows.markDirty();
        counts.markDirty();
    }

    @Override
    public Object getId(TripRow item) {
        return item.tripUpdateId();
    }

    @Override
    protected Stream<TripRow> fetchFromBackEnd(Query<TripRow, Void> query) {
        // The row page never counts: the total belongs to the size query, so a filter change costs
        // one count instead of one per query and a poll costs none at all.
        var items = rows.get(pageQuery(query, query.getOffset(), Math.max(query.getLimit(), 1)));
        if (items != null) {
            rowsLoaded = true;
        }
        updateLoading();
        return items == null ? Stream.empty() : items.stream();
    }

    /// Counts with a one-row page and reads its total, so the grid never transfers a full page just
    /// to display the scrollbar.
    ///
    /// The total is reused across polls and only re-counted when the filters change, an explicit
    /// refresh marks it dirty, or after {@link #COUNT_TTL_NANOS}, because an exact count over
    /// millions of live trips is the costly half of the query and moves slowly. While a count runs,
    /// the previous total keeps the scrollbar stable.
    @Override
    protected int sizeInBackEnd(Query<TripRow, Void> query) {
        var key = countKey(query);
        var counted = counts.get(key);
        if (counted == null) {
            return 0;
        }
        if (System.nanoTime() - counted.countedAtNanos() >= COUNT_TTL_NANOS) {
            counts.reload(key);
        }
        return (int) Math.min(counted.total(), Integer.MAX_VALUE);
    }

    private CountedTotal count(CountKey key) {
        var result = source.tripUpdates(countQuery(key), true);
        return new CountedTotal(result.total(), System.nanoTime());
    }

    private PageQuery countQuery(CountKey key) {
        return new PageQuery(
                key.feedId(),
                key.search(),
                key.agency(),
                key.route(),
                key.routeType(),
                null,
                null,
                null,
                0,
                1,
                key.sort(),
                key.descending());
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

    /// Whether the grid waits for its first rows: true from construction until the first row page
    /// lands, and again after a filter change drops every cached page. Polls and scroll loads keep
    /// it false, because cached rows stay on screen while they reload. The grid exposes this to
    /// its loading overlay.
    Signal<Boolean> loading() {
        return loading.asReadonly();
    }

    /// Runs on the UI thread when a row page lands: a loaded page ends the initial wait, then
    /// shares the failure reporting and refresh with the count.
    private void rowsSettled(PageQuery key, List<TripRow> value, RuntimeException failure) {
        if (failure == null) {
            rowsLoaded = true;
        }
        settled(key, value, failure);
    }

    /// Runs on the UI thread when a row page or a count lands: reports a failure once per distinct
    /// message and refreshes the provider, so push delivers what the cache now holds.
    private void settled(Object key, Object value, RuntimeException failure) {
        if (!attached.getAsBoolean()) {
            return;
        }
        if (failure == null) {
            lastError = null;
        } else {
            report(failure);
        }
        updateLoading();
        refreshAll();
    }

    /// Re-evaluates the overlay from the caches' own loading state: it covers the grid only while
    /// no rows have landed yet and a load is still running, so a poll or a scroll load never
    /// blurs rows that are already on screen.
    private void updateLoading() {
        loading.set(!rowsLoaded && (rows.isLoading() || counts.isLoading()));
    }

    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private void report(RuntimeException e) {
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
