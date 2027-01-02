package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridSortOrder;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.SortDirection;
import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.text.MessageFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.example.gtfsynq.ui.data.ClusterSizeFilter;
import org.example.gtfsynq.ui.data.PageLoader;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.support.BackgroundLoads;

/// A server-backed grid that loads rows lazily through Vaadin's callback data provider.
///
/// The fetch callback runs on the request thread while the session lock is held, so it never
/// calls the backend: it answers from an {@link AsyncPageCache}, which runs the page query on a
/// background thread and refreshes the provider through {@code UI.access} when the page lands.
/// Navigation therefore returns with a grid that fills in over push instead of holding the
/// session lock for the whole query. Totals are not needed for this; the grid stops asking when
/// the backend returns an empty page.
///
/// A view wraps the grid in a {@link GridLoadingPanel}, which blurs it while {@link #loading()}
/// says the first page has not landed yet.
public class LazyGrid<T> extends ConsoleGrid<T> {

    private static final int MIN_SEARCH_LENGTH = 3;

    private final AsyncPageCache<PageQuery, PagedResult<T>> pages;
    private final String defaultSort;
    private final SortDirection defaultDirection;
    private final String loadErrorPattern;
    private final Consumer<PagedResult<T>> onPageLoaded;
    private final ValueSignal<Boolean> loading = new ValueSignal<>(true);

    private String feedId;
    private String search;
    private Integer routeType;
    private Integer directionId;
    private Integer locationType;
    private ClusterSizeFilter clusterSize;
    private String lastError;
    private boolean pageLoaded;

    public LazyGrid(
            PageLoader<T> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer) {
        this(loader, defaultSort, defaultDirection, columnConfigurer, _ -> {});
    }

    /// @param onPageLoaded runs on the UI thread after each page that loaded successfully; a view
    ///     that reacts to the loaded rows (the feeds view's ingestion cadence, for example) hooks
    ///     here instead of inside the loader, which now runs on a background thread
    public LazyGrid(
            PageLoader<T> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer,
            Consumer<PagedResult<T>> onPageLoaded) {
        this(loader, defaultSort, defaultDirection, columnConfigurer, onPageLoaded, BackgroundLoads.executor());
    }

    /// @param executor where the page queries run; a test passes one that runs them on the calling
    ///     thread
    LazyGrid(
            PageLoader<T> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer,
            Consumer<PagedResult<T>> onPageLoaded,
            Executor executor) {
        super(columnConfigurer);
        this.defaultSort = defaultSort;
        this.defaultDirection = defaultDirection;
        this.onPageLoaded = onPageLoaded;
        // Resolve the localised pattern on the UI thread; the settled callback may run during a push.
        this.loadErrorPattern = getTranslation("grid.error.load", "{0}");
        this.pages = new AsyncPageCache<>(loader::load, executor, this::onPageSettled);

        setItems(this::fetch);
        getColumns().stream()
                .filter(column -> Objects.equals(defaultSort, column.getKey()))
                .findFirst()
                .ifPresent(column -> sort(List.of(new GridSortOrder<>(column, defaultDirection))));
    }

    /// Applies a feed filter.
    public void setFeedId(String value) {
        var normalized = value == null || value.isBlank() ? null : value;
        if (Objects.equals(feedId, normalized)) {
            return;
        }
        feedId = normalized;
        refresh();
    }

    /// Applies a search term; shorter terms are ignored, matching the REST API.
    public void setSearch(String value) {
        var term = value == null ? "" : value.strip();
        var normalized = term.length() >= MIN_SEARCH_LENGTH ? term : null;
        if (Objects.equals(search, normalized)) {
            return;
        }
        search = normalized;
        refresh();
    }

    /// Filters routes by GTFS route type; {@code null} means all types.
    public void setRouteType(Integer value) {
        if (Objects.equals(routeType, value)) {
            return;
        }
        routeType = value;
        refresh();
    }

    /// Filters trips by GTFS direction id; {@code null} means both directions.
    public void setDirectionId(Integer value) {
        if (Objects.equals(directionId, value)) {
            return;
        }
        directionId = value;
        refresh();
    }

    /// Filters stops by GTFS location type; {@code null} means all types.
    public void setLocationType(Integer value) {
        if (Objects.equals(locationType, value)) {
            return;
        }
        locationType = value;
        refresh();
    }

    /// Filters stop clusters by a size preset; {@code null} means all sizes.
    public void setClusterSize(ClusterSizeFilter value) {
        if (Objects.equals(clusterSize, value)) {
            return;
        }
        clusterSize = value;
        refresh();
    }

    /// Whether the grid waits for its first page: true from construction until the first page
    /// lands, and again after a filter change drops every cached page. Scroll loads and polls
    /// keep it false, because cached rows stay on screen while they reload. A view binds its
    /// loading overlay to this signal.
    public Signal<Boolean> loading() {
        return loading.asReadonly();
    }

    /// Reloads after a filter change: drops every cached page, so the grid refills from the
    /// backend under the new filter.
    public void refresh() {
        pages.invalidate();
        // A filter change blanks the grid, so the overlay covers it again until the first page
        // under the new filter lands. The re-fetch refreshAll triggers has not started its load
        // yet, so the signal is set directly instead of read back from the cache.
        pageLoaded = false;
        loading.set(true);
        getDataProvider().refreshAll();
    }

    /// Reloads after a poll: keeps the cached pages on screen and reloads them in the background.
    public void reload() {
        pages.markDirty();
        getDataProvider().refreshAll();
    }

    private Stream<T> fetch(Query<T, Void> query) {
        var key = pageQuery(query);
        var page = pages.get(key);
        if (page != null) {
            pageLoaded = true;
            // Read one page ahead, so a scroll usually hits the cache instead of waiting for a load.
            pages.get(nextPage(key));
        }
        updateLoading();
        return page == null ? Stream.empty() : page.items().stream();
    }

    /// Re-evaluates the overlay from the cache's own loading state: it covers the grid only while
    /// no page has landed yet and a load is still running, so a scroll load or a poll never blurs
    /// rows that are already on screen.
    private void updateLoading() {
        loading.set(!pageLoaded && pages.isLoading());
    }

    /// The page request a fetch asks for, with the grid's current filters applied.
    private PageQuery pageQuery(Query<T, Void> query) {
        var order = query.getSortOrders().stream().findFirst().orElse(null);
        var sortKey = order == null ? defaultSort : order.getSorted();
        var descending = order == null
                ? defaultDirection == SortDirection.DESCENDING
                : order.getDirection() == SortDirection.DESCENDING;

        var size = Math.max(query.getLimit(), 1);
        var page = query.getOffset() / size;

        return new PageQuery(
                feedId,
                search == null ? "" : search,
                null,
                null,
                routeType,
                directionId,
                locationType,
                clusterSize,
                page,
                size,
                sortKey,
                descending);
    }

    private static PageQuery nextPage(PageQuery key) {
        return new PageQuery(
                key.feedId(),
                key.search(),
                key.agency(),
                key.route(),
                key.routeType(),
                key.directionId(),
                key.locationType(),
                key.clusterSize(),
                key.page() + 1,
                key.size(),
                key.sort(),
                key.descending());
    }

    /// Runs on the UI thread when a page load lands: refreshes the provider so push delivers the
    /// rows, hands a loaded page to the view's hook, and reports a failure once per distinct
    /// message.
    private void onPageSettled(PageQuery key, PagedResult<T> page, RuntimeException failure) {
        if (!isAttached()) {
            return;
        }
        if (failure == null) {
            pageLoaded = true;
            lastError = null;
            onPageLoaded.accept(page);
        } else {
            var message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            if (!message.equals(lastError)) {
                lastError = message;
                Notification.show(
                        MessageFormat.format(loadErrorPattern, message), 5000, Notification.Position.BOTTOM_END);
            }
        }
        updateLoading();
        getDataProvider().refreshAll();
    }
}
