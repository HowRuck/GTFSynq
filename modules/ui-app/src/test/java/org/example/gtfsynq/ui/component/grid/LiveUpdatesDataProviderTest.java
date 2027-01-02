package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.QuerySortOrder;
import com.vaadin.flow.data.provider.SortDirection;
import java.util.List;
import org.example.gtfsynq.ui.data.DataAccessException;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.data.TripRow;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// The live provider's side of the async contract: fetch and size answer from the cache and
/// schedule their backend query instead of blocking, a poll serves stale rows while it reloads,
/// and the count keeps its TTL.
class LiveUpdatesDataProviderTest {

    private final ManualExecutor executor = new ManualExecutor();
    private final FakeSource client = new FakeSource();
    private final LiveUpdatesDataProvider provider = new LiveUpdatesDataProvider(
            client, "lastSeenAt", SortDirection.DESCENDING, message -> message, executor, () -> true);

    @BeforeEach
    void noUiCurrent() {
        // A landed load delivers through UI.access only when a UI is current; these tests read the
        // cache through the provider instead.
        UI.setCurrent(null);
    }

    @Test
    void loadsOnePageOfTripsAndCountsThem() {
        assertThat(provider.size(query(0, 25)))
                .as("the count is scheduled, not blocking")
                .isEqualTo(0);
        executor.runAll();
        assertThat(provider.size(query(0, 25))).isEqualTo(2);

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("the row page loads in the background too")
                .isEmpty();
        executor.runAll();
        assertThat(provider.fetch(query(0, 25)).toList()).hasSize(2);

        assertThat(client.lastQuery.sort()).isEqualTo("lastSeenAt");
        assertThat(client.lastQuery.descending()).isTrue();
        assertThat(client.lastQuery.page()).isEqualTo(0);
        assertThat(client.lastQuery.size()).isEqualTo(25);
    }

    @Test
    void pagesByTheRequestedOffset() {
        provider.fetch(query(50, 25));
        executor.runAll();

        assertThat(client.lastQuery.page()).isEqualTo(2);
        assertThat(client.lastQuery.size()).isEqualTo(25);
    }

    @Test
    void usesTheTripUpdateIdAsStableRowIdentityAcrossRefreshes() {
        provider.fetch(query(0, 25));
        executor.runAll();
        var before = provider.fetch(query(0, 25)).findFirst().orElseThrow();
        var after = before.withCurrentDelay(240);

        assertThat(provider.getId(before)).isEqualTo(before.tripUpdateId());
        assertThat(provider.getId(after))
                .as("a poll changes the row, not its identity")
                .isEqualTo(provider.getId(before));
    }

    @Test
    void passesTheSearchTermToTheBackend() {
        provider.setSearch("12ab");

        provider.fetch(query(0, 25));
        executor.runAll();

        assertThat(client.lastQuery.search())
                .as("the backend does the filtering, not the grid")
                .isEqualTo("12ab");
    }

    @Test
    void passesTheAgencyFilterToTheBackend() {
        provider.setAgency("Verkehrsgemeinschaft Osnabrück");

        provider.fetch(query(0, 25));
        executor.runAll();

        assertThat(client.lastQuery.agency()).isEqualTo("Verkehrsgemeinschaft Osnabrück");
    }

    @Test
    void passesTheRouteFiltersToTheBackend() {
        provider.setRoute("221");
        provider.setRouteType(3);

        provider.fetch(query(0, 25));
        executor.runAll();

        assertThat(client.lastQuery.route()).isEqualTo("221");
        assertThat(client.lastQuery.routeType()).isEqualTo(3);
    }

    @Test
    void countsOncePerFilterCombination() {
        provider.size(query(0, 25));
        executor.runAll();
        provider.size(query(25, 25));
        assertThat(executor.pending())
                .as("the count does not depend on the page offset")
                .isEqualTo(0);
        assertThat(client.calls).isEqualTo(1);

        provider.setRouteType(3);
        provider.size(query(0, 25));
        assertThat(executor.pending())
                .as("a changed filter needs a fresh count")
                .isEqualTo(1);
        executor.runAll();
        assertThat(client.calls).isEqualTo(2);
    }

    @Test
    void doesNotCountARowPage() {
        provider.fetch(query(0, 25));
        executor.runAll();

        assertThat(client.calls).isEqualTo(1);
        assertThat(client.lastCount)
                .as("the row page leaves the total to the size query")
                .isFalse();
    }

    @Test
    void countsTheSizeQuery() {
        provider.size(query(0, 25));
        executor.runAll();

        assertThat(client.lastCount).isTrue();
    }

    @Test
    void servesStaleRowsWhileAPollReloads() {
        provider.fetch(query(0, 25));
        executor.runAll();
        var stale = provider.fetch(query(0, 25)).toList();

        client.bump();
        provider.markDirty();

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("the stale rows stay on screen during the reload")
                .isEqualTo(stale);
        assertThat(executor.pending()).isEqualTo(1);

        executor.runAll();

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("the fresh rows replace them when the load lands")
                .isNotEqualTo(stale);
    }

    @Test
    void doesNotRetryAFailedPageUntilMarkDirty() {
        client.failing = true;

        assertThat(provider.fetch(query(0, 25)).toList()).isEmpty();
        executor.runAll();

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("the failure is not retried on every fetch")
                .isEmpty();
        assertThat(executor.pending()).isEqualTo(0);

        provider.markDirty();

        assertThat(provider.fetch(query(0, 25)).toList()).isEmpty();
        assertThat(executor.pending()).as("a poll retries the failed page").isEqualTo(1);
    }

    @Test
    void dropsALateAnswerAfterAFilterChange() {
        provider.fetch(query(0, 25));
        provider.setSearch("12ab");
        executor.runAll();

        assertThat(provider.fetch(query(0, 25)).toList())
                .as("the old filter's answer is dropped, not served under the new one")
                .isEmpty();
        executor.runAll();
        assertThat(client.lastQuery.search()).isEqualTo("12ab");
    }

    @Test
    void theLoadingSignalCoversTheGridUntilTheFirstRowsLand() {
        try (var _ = new TestUi()) {
            assertThat(provider.loading().peek())
                    .as("constructed waiting for its first rows")
                    .isTrue();

            provider.fetch(query(0, 25));
            provider.size(query(0, 25));
            assertThat(provider.loading().peek())
                    .as("the loads in flight keep the overlay up")
                    .isTrue();
            executor.runAll();
            assertThat(provider.loading().peek())
                    .as("the first rows lift the overlay")
                    .isFalse();

            client.bump();
            provider.markDirty();
            provider.fetch(query(0, 25));
            assertThat(provider.loading().peek())
                    .as("a poll serves stale rows without the overlay")
                    .isFalse();
            executor.runAll();

            provider.setFeedId("feed-1");
            assertThat(provider.loading().peek())
                    .as("a filter change blanks the grid, so the overlay returns")
                    .isTrue();
        }
    }

    @Test
    void aFailedInitialLoadLiftsTheOverlayInsteadOfSpinningForever() {
        try (var _ = new TestUi()) {
            client.failing = true;

            provider.fetch(query(0, 25));
            executor.runAll();

            assertThat(provider.loading().peek())
                    .as("the failure already notifies; the overlay must not spin forever")
                    .isFalse();
        }
    }

    private static Query<TripRow, Void> query(int offset, int limit) {
        return new Query<>(offset, limit, List.<QuerySortOrder>of(), null, null);
    }

    private static final class FakeSource implements LiveTripSource {

        private int calls;
        private int version;
        private boolean failing;
        private PageQuery lastQuery;
        private boolean lastCount;

        @Override
        public PagedResult<TripRow> tripUpdates(PageQuery query, boolean count) {
            calls++;
            lastQuery = query;
            lastCount = count;
            if (failing) {
                throw new DataAccessException("broken", null);
            }
            var items = List.of(TripRow.stub(10 + version * 100), TripRow.stub(20 + version * 100));
            return new PagedResult<>(items, items.size());
        }

        void bump() {
            version++;
        }

        @Override
        public TripRow tripRow(long tripUpdateId) {
            throw new UnsupportedOperationException("the provider loads pages, not single rows");
        }

        @Override
        public List<String> feedIds() {
            throw new UnsupportedOperationException("the provider never asks for filter options");
        }

        @Override
        public List<String> agencyNames(String feedId) {
            throw new UnsupportedOperationException("the provider never asks for filter options");
        }
    }
}
