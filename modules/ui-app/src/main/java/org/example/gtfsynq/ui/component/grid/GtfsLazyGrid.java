package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.SortDirection;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.example.gtfsynq.ui.data.ClusterSizeFilter;
import org.example.gtfsynq.ui.data.PageLoader;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.support.BackgroundLoads;

/// The {@link LazyGrid} adapter for the GTFS query shape: a lazy grid whose fetches map onto
/// {@link PageQuery}, with the console's filters as its state.
///
/// The filters (feed, search, route type, direction, location type, cluster size) live here
/// rather than in the generic {@link LazyGrid}, so the lazy-loading machinery stays reusable for
/// backends that shape their queries differently. Each setter normalizes its value, applies it
/// only when it changed, and refreshes the grid, which drops the cached pages.
public class GtfsLazyGrid<T> extends LazyGrid<T, PageQuery> {

    private static final int MIN_SEARCH_LENGTH = 3;

    private String feedId;
    private String search;
    private Integer routeType;
    private Integer directionId;
    private Integer locationType;
    private ClusterSizeFilter clusterSize;

    public GtfsLazyGrid(
            PageLoader<T, PageQuery> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer) {
        this(loader, defaultSort, defaultDirection, columnConfigurer, _ -> {});
    }

    /// @param onPageLoaded runs on the UI thread after each page that loaded successfully; a view
    ///     that reacts to the loaded rows (the feeds view's ingestion cadence, for example) hooks
    ///     here instead of inside the loader, which now runs on a background thread
    public GtfsLazyGrid(
            PageLoader<T, PageQuery> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer,
            Consumer<PagedResult<T>> onPageLoaded) {
        this(loader, defaultSort, defaultDirection, columnConfigurer, onPageLoaded, BackgroundLoads.executor());
    }

    /// @param executor where the page queries run; a test passes one that runs them on the calling
    ///     thread
    GtfsLazyGrid(
            PageLoader<T, PageQuery> loader,
            String defaultSort,
            SortDirection defaultDirection,
            Consumer<Grid<T>> columnConfigurer,
            Consumer<PagedResult<T>> onPageLoaded,
            Executor executor) {
        super(loader, defaultSort, defaultDirection, columnConfigurer, onPageLoaded, executor);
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

    /// The page request a fetch asks for, with the grid's current filters applied.
    @Override
    protected PageQuery key(Query<T, Void> query) {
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

    @Override
    protected PageQuery next(PageQuery key) {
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
}
