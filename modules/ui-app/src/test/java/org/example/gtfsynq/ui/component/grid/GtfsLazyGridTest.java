package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.provider.DataProvider;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.QuerySortOrder;
import com.vaadin.flow.data.provider.SortDirection;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.example.gtfsynq.ui.data.ClusterSizeFilter;
import org.example.gtfsynq.ui.data.PageLoader;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.junit.jupiter.api.Test;

/// The GTFS adapter's side of the contract: the filters normalize and refresh only on change,
/// and a fetch maps onto a {@link PageQuery} carrying the filters, the page window and the sort.
class GtfsLazyGridTest {

    private final ManualExecutor executor = new ManualExecutor();
    private final FakeLoader loader = new FakeLoader();

    @Test
    void aFetchMapsOntoPageQueryWithFiltersWindowAndSortDefaults() {
        var grid = grid();
        grid.setFeedId("feed-1");
        grid.setSearch("stop");
        grid.setRouteType(3);
        grid.setDirectionId(1);
        grid.setLocationType(2);
        grid.setClusterSize(ClusterSizeFilter.MERGED);

        provider(grid).fetch(query(50, 25));
        executor.runAll();

        var sent = loader.queries.getFirst();
        assertThat(sent.feedId()).isEqualTo("feed-1");
        assertThat(sent.search()).isEqualTo("stop");
        assertThat(sent.routeType()).isEqualTo(3);
        assertThat(sent.directionId()).isEqualTo(1);
        assertThat(sent.locationType()).isEqualTo(2);
        assertThat(sent.clusterSize()).isEqualTo(ClusterSizeFilter.MERGED);
        assertThat(sent.page()).isEqualTo(2);
        assertThat(sent.size()).isEqualTo(25);
        assertThat(sent.sort())
                .as("a fetch without an order falls back to the default sort")
                .isEqualTo("stopName");
        assertThat(sent.descending()).isFalse();
    }

    @Test
    void aFetchSortOrderWinsOverTheDefault() {
        var grid = grid();
        Query<String, Void> sorted =
                new Query<>(0, 25, List.of(new QuerySortOrder("stopId", SortDirection.DESCENDING)), null, null);

        provider(grid).fetch(sorted);
        executor.runAll();

        assertThat(loader.queries.getFirst().sort()).isEqualTo("stopId");
        assertThat(loader.queries.getFirst().descending()).isTrue();
    }

    @Test
    void aShortSearchTermIsIgnoredAndABlankFeedMeansNoFilter() {
        var grid = grid();
        var provider = provider(grid);

        provider.fetch(query(0, 25));
        executor.runAll();

        grid.setSearch("ab");
        grid.setFeedId("  ");

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("neither change refreshed, so the cached page still serves")
                .hasSize(25);
        executor.runAll();

        grid.setSearch("abc");

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("a real search term drops the cached pages")
                .isEmpty();
        assertThat(executor.pending()).isEqualTo(1);
        executor.runAll();
        assertThat(loader.queries.getLast().search()).isEqualTo("abc");
    }

    @Test
    void anUnchangedFilterDoesNotRefresh() {
        var grid = grid();
        var provider = provider(grid);

        grid.setFeedId("feed-1");
        provider.fetch(query(0, 25));
        executor.runAll();

        grid.setFeedId("feed-1");

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("the same value applies no change, so the cache still serves")
                .hasSize(25);
    }

    @Test
    void theReadAheadAsksForTheNextPageUnderTheSameFilters() {
        var grid = grid();
        var provider = provider(grid);
        grid.setFeedId("feed-1");

        provider.fetch(query(0, 25));
        executor.runAll();
        provider.fetch(query(0, 25));

        assertThat(executor.pending()).as("the hit reads one page ahead").isEqualTo(1);
        executor.runAll();

        var ahead = loader.queries.getLast();
        assertThat(ahead.page()).isEqualTo(1);
        assertThat(ahead.feedId()).as("the read-ahead keeps the filters").isEqualTo("feed-1");
        assertThat(ahead.sort()).isEqualTo("stopName");
    }

    /// A grid whose loads run on the manual executor. The bare UI current covers the
    /// constructor's translation lookup; it is cleared again so a landed load waits in the cache
    /// instead of delivering through a session-less UI.
    private GtfsLazyGrid<String> grid() {
        UI.setCurrent(new UI());
        try {
            return new GtfsLazyGrid<>(
                    loader, "stopName", SortDirection.ASCENDING, GtfsLazyGridTest::columns, _ -> {}, executor);
        } finally {
            UI.setCurrent(null);
        }
    }

    /// The grid's provider with its filter type pinned: the grid sets a void-filter callback
    /// provider, which {@code getDataProvider()} only exposes as a wildcard.
    @SuppressWarnings("unchecked")
    private static DataProvider<String, Void> provider(GtfsLazyGrid<String> grid) {
        return (DataProvider<String, Void>) grid.getDataProvider();
    }

    private static void columns(Grid<String> grid) {
        grid.addColumn(value -> value).setKey("stopName").setSortable(true);
    }

    private static Query<String, Void> query(int offset, int limit) {
        return new Query<>(offset, limit, List.<QuerySortOrder>of(), null, null);
    }

    private static final class FakeLoader implements PageLoader<String, PageQuery> {
        private final List<PageQuery> queries = new ArrayList<>();

        @Override
        public PagedResult<String> load(PageQuery query) {
            queries.add(query);
            var items = IntStream.range(0, query.size())
                    .mapToObj(i -> "row-" + (query.page() * query.size() + i))
                    .toList();
            return new PagedResult<>(items, 1000);
        }
    }
}
