package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.data.provider.Query;
import com.vaadin.flow.data.provider.QuerySortOrder;
import com.vaadin.flow.data.provider.SortDirection;
import java.util.List;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

class LiveUpdatesDataProviderTest {

    private final FakeSource client = new FakeSource();
    private final LiveUpdatesDataProvider provider =
            new LiveUpdatesDataProvider(client, "lastSeenAt", SortDirection.DESCENDING, message -> message);

    @Test
    void loadsOnePageOfTripsAndCountsThem() {
        assertThat(provider.size(query(0, 25))).isEqualTo(2);
        assertThat(provider.fetch(query(0, 25)).count()).isEqualTo(2);

        assertThat(client.lastQuery.sort()).isEqualTo("lastSeenAt");
        assertThat(client.lastQuery.descending()).isTrue();
        assertThat(client.lastQuery.page()).isEqualTo(0);
        assertThat(client.lastQuery.size()).isEqualTo(25);
    }

    @Test
    void pagesByTheRequestedOffset() {
        provider.fetch(query(50, 25)).count();

        assertThat(client.lastQuery.page()).isEqualTo(2);
        assertThat(client.lastQuery.size()).isEqualTo(25);
    }

    @Test
    void usesTheTripUpdateIdAsStableRowIdentityAcrossRefreshes() {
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

        provider.fetch(query(0, 25)).count();

        assertThat(client.lastQuery.search())
                .as("the backend does the filtering, not the grid")
                .isEqualTo("12ab");
    }

    @Test
    void passesTheAgencyFilterToTheBackend() {
        provider.setAgency("Verkehrsgemeinschaft Osnabrück");

        provider.fetch(query(0, 25)).count();

        assertThat(client.lastQuery.agency()).isEqualTo("Verkehrsgemeinschaft Osnabrück");
    }

    @Test
    void passesTheRouteFiltersToTheBackend() {
        provider.setRoute("221");
        provider.setRouteType(3);

        provider.fetch(query(0, 25)).count();

        assertThat(client.lastQuery.route()).isEqualTo("221");
        assertThat(client.lastQuery.routeType()).isEqualTo(3);
    }

    @Test
    void countsOncePerFilterCombination() {
        provider.size(query(0, 25));
        provider.size(query(25, 25));
        assertThat(client.calls)
                .as("the count does not depend on the page offset")
                .isEqualTo(1);

        provider.setRouteType(3);
        provider.size(query(0, 25));
        assertThat(client.calls).as("a changed filter needs a fresh count").isEqualTo(2);
    }

    @Test
    void doesNotCountARowPage() {
        provider.fetch(query(0, 25)).count();

        assertThat(client.calls).isEqualTo(1);
        assertThat(client.lastCount)
                .as("the row page leaves the total to the size query")
                .isFalse();
    }

    @Test
    void countsTheSizeQuery() {
        provider.size(query(0, 25));

        assertThat(client.lastCount).isTrue();
    }

    private static Query<TripRow, Void> query(int offset, int limit) {
        return new Query<>(offset, limit, List.<QuerySortOrder>of(), null, null);
    }

    private static final class FakeSource implements LiveTripSource {

        private int calls;
        private PageQuery lastQuery;
        private boolean lastCount;

        @Override
        public PagedResult<TripRow> tripUpdates(PageQuery query, boolean count) {
            calls++;
            lastQuery = query;
            lastCount = count;
            var items = List.of(TripRow.stub(10), TripRow.stub(20));
            return new PagedResult<>(items, items.size());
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
