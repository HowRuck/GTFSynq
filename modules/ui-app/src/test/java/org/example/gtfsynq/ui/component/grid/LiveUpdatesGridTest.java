package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.grid.ColumnTextAlign;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.provider.SortDirection;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.StopRow.StopEvent;
import org.example.gtfsynq.ui.data.TripRow;
import org.junit.jupiter.api.Test;

class LiveUpdatesGridTest {

    @Test
    void prefersStaticDisplayNamesAndFallsBackToIds() {
        var named = row("Trip 1", "10", "Central - North");

        assertThat(named.tripName()).isEqualTo("Trip 1");
        assertThat(named.routeName()).isEqualTo("Central - North");
        assertThat(row(null, "10", null).routeName())
                .as("the short name stands in for a missing long one")
                .isEqualTo("10");

        var unnamed = row(null, null, null);
        assertThat(unnamed.tripName()).isEqualTo("trip-id");
        assertThat(unnamed.routeName()).isEqualTo("route-id");
    }

    /// A row with the identity and the three static names filled in; the rest is what the test does
    /// not look at.
    private static TripRow row(String tripShortName, String routeShortName, String routeLongName) {
        return new TripRow(
                1,
                "feed",
                "trip-id",
                tripShortName,
                "route-id",
                routeShortName,
                routeLongName,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void prefersStaticStopNameAndFallsBackToStopId() {
        assertThat(Columns.stopName(stop("Central Station"))).isEqualTo("Central Station");
        assertThat(Columns.stopName(stop(null)))
                .as("a stop without a name falls back to its id")
                .isEqualTo("stop-id");
    }

    private static StopRow stop(String stopName) {
        return new StopRow(
                1,
                "stop-id",
                null,
                stopName,
                new StopEvent(null, null, null),
                new StopEvent(null, null, null),
                true,
                false,
                null,
                null);
    }

    @Test
    void fallsBackToTheNumericCodeForExtendedRouteTypes() {
        assertThat(Filters.ROUTE_TYPES.contains(100)).isFalse();

        assertThat(Columns.routeTypeLabel(new Grid<TripRow>(), 100)).isEqualTo("100");
    }

    @Test
    void colorsDelaysByHowEarlyOrLateTheyAre() {
        assertThat(Columns.delayPart(-61)).isEqualTo("delay-early");
        assertThat(Columns.delayPart(0)).isEqualTo("delay-on-time");
        assertThat(Columns.delayPart(61)).isEqualTo("delay-late");
        assertThat(Columns.delayPart(300)).isEqualTo("delay-severe");
        assertThat(Columns.delayPart(null)).isNull();
    }

    @Test
    void buildsATripTableWithTheTripColumnFirst() {
        UI.setCurrent(new UI());
        try {
            var grid = new LiveUpdatesGrid(TestTripSource.EMPTY, "lastSeenAt", SortDirection.DESCENDING);

            assertThat(grid.getColumns().size()).isEqualTo(11);
            assertThat(grid.getColumns().getFirst().getKey()).isEqualTo("tripId");
            assertThat(grid.getColumnByKey("lastSeenAt")).isNotNull();
            assertThat(grid.getColumnByKey("feedTs")).isNull();
            assertThat(grid.getColumnByKey("routeType")).isNotNull();
            assertThat(grid.getColumnByKey("open")).isNotNull();
            var dataColumns = grid.getColumns().stream()
                    .filter(column -> !"open".equals(column.getKey()))
                    .toList();
            assertThat(dataColumns.stream().allMatch(Grid.Column::isAutoWidth)).isTrue();
            assertThat(dataColumns.stream().allMatch(Grid.Column::isResizable)).isTrue();
            assertThat(dataColumns.stream().allMatch(column -> column.getFlexGrow() == 1))
                    .isTrue();
            var open = grid.getColumnByKey("open");
            assertThat(open.isAutoWidth()).isFalse();
            assertThat(open.isResizable()).isFalse();
            assertThat(open.getFlexGrow()).isEqualTo(0);
            assertThat(grid.getColumns().stream().allMatch(column -> column.getTextAlign() == ColumnTextAlign.START))
                    .isTrue();

            var currentDelay = grid.getColumnByKey("currentDelay").getPartNameGenerator();
            assertThat(currentDelay.apply(TripRow.stub(1).withCurrentDelay(120)))
                    .isEqualTo("delay-late");
            assertThat(currentDelay.apply(TripRow.stub(1))).isNull();

            assertThat(grid.getHeaderRows().size())
                    .as("group, column headers and the inline filter row")
                    .isEqualTo(3);
            var filters = grid.getHeaderRows().get(2);
            assertThat(filters.getCell(grid.getColumnByKey("feed")).getComponent())
                    .as("feed filter")
                    .isNotNull();
            assertThat(filters.getCell(grid.getColumnByKey("agency")).getComponent())
                    .as("agency filter")
                    .isNotNull();
            assertThat(filters.getCell(grid.getColumnByKey("routeId")).getComponent())
                    .as("route filter")
                    .isNotNull();
            assertThat(filters.getCell(grid.getColumnByKey("routeType")).getComponent())
                    .as("route-type filter")
                    .isNotNull();

            var groups = grid.getHeaderRows().getFirst();
            assertThat(groups.getCells().size())
                    .as("three groups plus the ungrouped open column")
                    .isEqualTo(4);
            assertThat(groups.getCell(grid.getColumnByKey("tripId")).getText())
                    .isEqualTo(grid.getTranslation("column.group.trip"));
            assertThat(groups.getCell(grid.getColumnByKey("startDate")).getText())
                    .isEqualTo(grid.getTranslation("column.group.service"));
            assertThat(groups.getCell(grid.getColumnByKey("lastSeenAt")).getText())
                    .isEqualTo(grid.getTranslation("column.group.status"));
        } finally {
            UI.setCurrent(null);
        }
    }
}
