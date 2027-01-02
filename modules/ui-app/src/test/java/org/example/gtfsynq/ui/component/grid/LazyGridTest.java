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
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.PageLoader;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.Test;

/// The generic grid's side of the async contract: a fetch answers from the cache and never
/// blocks, a miss loads in the background, a hit prefetches the next page, and refresh and reload
/// differ in whether the cached rows stay on screen. The query shape below is a test adapter's
/// own; the GTFS shape is {@link GtfsLazyGridTest}'s subject.
class LazyGridTest {

    /// The query shape this test's adapter maps fetches onto: the page window and the sort.
    private record TestKey(int page, int size, String sort, boolean descending) {}

    private final ManualExecutor executor = new ManualExecutor();
    private final FakeLoader loader = new FakeLoader();

    @Test
    void aMissLoadsInTheBackgroundAndAHitServesTheCache() {
        var provider = provider(grid());

        assertThat(provider.fetch(query(0, 50)).toList())
                .as("a miss answers empty, not blocking")
                .isEmpty();
        assertThat(executor.pending()).isEqualTo(1);

        executor.runAll();

        assertThat(provider.fetch(query(0, 50)).toList()).hasSize(50);
        assertThat(loader.queries).hasSize(1);
        assertThat(loader.queries.getFirst().page()).isEqualTo(0);
    }

    @Test
    void aHitPrefetchesTheNextPage() {
        var provider = provider(grid());

        provider.fetch(query(0, 50));
        executor.runAll();
        provider.fetch(query(0, 50));

        assertThat(executor.pending()).as("the hit reads one page ahead").isEqualTo(1);
        executor.runAll();
        assertThat(loader.queries.get(1).page()).isEqualTo(1);

        provider.fetch(query(0, 50));
        assertThat(executor.pending())
                .as("a cached look-ahead schedules nothing")
                .isEqualTo(0);
    }

    @Test
    void refreshDropsTheCachedPages() {
        var grid = grid();
        var provider = provider(grid);

        provider.fetch(query(0, 50));
        executor.runAll();

        grid.refresh();

        assertThat(provider.fetch(query(0, 50)).toList())
                .as("a filter change refills from the backend")
                .isEmpty();
        assertThat(executor.pending()).isEqualTo(1);
    }

    @Test
    void reloadServesTheCachedPageWhileItReloads() {
        var grid = grid();
        var provider = provider(grid);

        provider.fetch(query(0, 50));
        executor.runAll();
        loader.bump();

        grid.reload();

        var served = provider.fetch(query(0, 50)).toList();
        assertThat(served).as("the stale rows stay on screen").hasSize(50);
        assertThat(served.getFirst()).startsWith("v0-");

        executor.runAll();

        assertThat(provider.fetch(query(0, 50)).toList().getFirst()).startsWith("v1-");
    }

    @Test
    void aFailedPageIsNotRetriedUntilReload() {
        var grid = grid();
        var provider = provider(grid);
        loader.failing = true;

        assertThat(provider.fetch(query(0, 50)).toList()).isEmpty();
        executor.runAll();

        assertThat(provider.fetch(query(0, 50)).toList())
                .as("the failure is not retried on every fetch")
                .isEmpty();
        assertThat(executor.pending()).isEqualTo(0);

        grid.reload();

        assertThat(provider.fetch(query(0, 50)).toList()).isEmpty();
        assertThat(executor.pending()).as("a poll retries the failed page").isEqualTo(1);
    }

    @Test
    void thePageHookRunsOnTheUiThreadWhenALoadLands() {
        try (var ui = new TestUi()) {
            var hooked = new ArrayList<PagedResult<String>>();
            var grid = ui.show(new TestGrid(loader, hooked::add, executor));

            provider(grid).fetch(query(0, 50));
            executor.runAll();

            assertThat(hooked).hasSize(1);
            assertThat(hooked.getFirst().items()).hasSize(50);
        }
    }

    @Test
    void theLoadingSignalCoversTheGridUntilTheFirstPageLands() {
        try (var ui = new TestUi()) {
            var grid = ui.show(new TestGrid(loader, _ -> {}, executor));

            assertThat(grid.loading().peek())
                    .as("constructed waiting for its first page")
                    .isTrue();

            provider(grid).fetch(query(0, 50));
            assertThat(grid.loading().peek())
                    .as("the miss keeps the overlay up while the load runs")
                    .isTrue();
            executor.runAll();
            assertThat(grid.loading().peek())
                    .as("the first page lifts the overlay")
                    .isFalse();

            provider(grid).fetch(query(50, 50));
            assertThat(grid.loading().peek())
                    .as("a scroll load never blurs rows on screen")
                    .isFalse();
            executor.runAll();

            grid.reload();
            assertThat(grid.loading().peek())
                    .as("a poll serves stale rows without the overlay")
                    .isFalse();

            grid.refresh();
            assertThat(grid.loading().peek())
                    .as("a filter change blanks the grid, so the overlay returns")
                    .isTrue();
            provider(grid).fetch(query(0, 50));
            executor.runAll();
            assertThat(grid.loading().peek())
                    .as("the first page under the new filter lifts it again")
                    .isFalse();
        }
    }

    @Test
    void aScrollMissDoesNotShrinkTheItemCount() {
        try (var ui = new TestUi()) {
            var grid = ui.show(new TestGrid(loader, _ -> {}, executor));

            provider(grid).fetch(query(0, 50));
            executor.runAll();

            assertThat(grid.getDataCommunicator().getDataProviderSize())
                    .as("the landed page's total becomes the exact item count")
                    .isEqualTo(1000);

            assertThat(provider(grid).fetch(query(500, 50)).toList())
                    .as("a scroll to a page that is still loading answers empty")
                    .isEmpty();

            assertThat(grid.getDataCommunicator().getDataProviderSize())
                    .as("the exact count keeps the size stable while the scroll page loads")
                    .isEqualTo(1000);
        }
    }

    /// A grid whose loads run on the manual executor, constructed the way a view constructs it.
    /// The bare UI current covers the constructor's translation lookup; it is cleared again so a
    /// landed load waits in the cache instead of delivering through a session-less UI.
    private TestGrid grid() {
        UI.setCurrent(new UI());
        try {
            return new TestGrid(loader, _ -> {}, executor);
        } finally {
            UI.setCurrent(null);
        }
    }

    /// The grid's provider with its filter type pinned: the grid sets a void-filter callback
    /// provider, which {@code getDataProvider()} only exposes as a wildcard.
    @SuppressWarnings("unchecked")
    private static DataProvider<String, Void> provider(LazyGrid<String, ?> grid) {
        return (DataProvider<String, Void>) grid.getDataProvider();
    }

    private static void columns(Grid<String> grid) {
        grid.addColumn(value -> value).setKey("value").setSortable(true);
    }

    private static Query<String, Void> query(int offset, int limit) {
        return new Query<>(offset, limit, List.<QuerySortOrder>of(), null, null);
    }

    /// The smallest adapter over the generic grid: keys are the page window, the read-ahead is
    /// the next page, and the sort defaults where a fetch carries no order.
    private static final class TestGrid extends LazyGrid<String, TestKey> {

        TestGrid(PageLoader<String, TestKey> loader, Consumer<PagedResult<String>> onPageLoaded, Executor executor) {
            super(loader, "value", SortDirection.ASCENDING, LazyGridTest::columns, onPageLoaded, executor);
        }

        @Override
        protected TestKey key(Query<String, Void> query) {
            var order = query.getSortOrders().stream().findFirst().orElse(null);
            var size = Math.max(query.getLimit(), 1);
            return new TestKey(
                    query.getOffset() / size,
                    size,
                    order == null ? defaultSort : order.getSorted(),
                    order != null && order.getDirection() == SortDirection.DESCENDING);
        }

        @Override
        protected TestKey next(TestKey key) {
            return new TestKey(key.page() + 1, key.size(), key.sort(), key.descending());
        }
    }

    private static final class FakeLoader implements PageLoader<String, TestKey> {
        private final List<TestKey> queries = new ArrayList<>();
        private int version;
        private boolean failing;

        @Override
        public PagedResult<String> load(TestKey key) {
            queries.add(key);
            if (failing) {
                throw new DataAccessException("broken", null);
            }
            var items = IntStream.range(0, key.size())
                    .mapToObj(i -> "v" + version + "-" + (key.page() * key.size() + i))
                    .toList();
            return new PagedResult<>(items, 1000);
        }

        void bump() {
            version++;
        }
    }
}
