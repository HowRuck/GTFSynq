package org.example.gtfsynq.ui.component.grid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

        assertEquals("Trip 1", named.tripName());
        assertEquals("Central - North", named.routeName());
        assertEquals("10", row(null, "10", null).routeName(), "the short name stands in for a missing long one");

        var unnamed = row(null, null, null);
        assertEquals("trip-id", unnamed.tripName());
        assertEquals("route-id", unnamed.routeName());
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
        assertEquals("Central Station", Columns.stopName(stop("Central Station")));
        assertEquals("stop-id", Columns.stopName(stop(null)), "a stop without a name falls back to its id");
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
        assertFalse(Filters.ROUTE_TYPES.contains(100));

        assertEquals("100", Columns.routeTypeLabel(new Grid<TripRow>(), 100));
    }

    @Test
    void colorsDelaysByHowEarlyOrLateTheyAre() {
        assertEquals("delay-early", Columns.delayPart(-61));
        assertEquals("delay-on-time", Columns.delayPart(0));
        assertEquals("delay-late", Columns.delayPart(61));
        assertEquals("delay-severe", Columns.delayPart(300));
        assertNull(Columns.delayPart(null));
    }

    @Test
    void buildsATripTableWithTheTripColumnFirst() {
        UI.setCurrent(new UI());
        try {
            var grid = new LiveUpdatesGrid(TestTripSource.EMPTY, "lastSeenAt", SortDirection.DESCENDING);

            assertEquals(11, grid.getColumns().size());
            assertEquals("tripId", grid.getColumns().getFirst().getKey());
            assertNotNull(grid.getColumnByKey("lastSeenAt"));
            assertNull(grid.getColumnByKey("feedTs"));
            assertNotNull(grid.getColumnByKey("routeType"));
            assertNotNull(grid.getColumnByKey("open"));
            var dataColumns = grid.getColumns().stream()
                    .filter(column -> !"open".equals(column.getKey()))
                    .toList();
            assertTrue(dataColumns.stream().allMatch(Grid.Column::isAutoWidth));
            assertTrue(dataColumns.stream().allMatch(Grid.Column::isResizable));
            assertTrue(dataColumns.stream().allMatch(column -> column.getFlexGrow() == 1));
            var open = grid.getColumnByKey("open");
            assertFalse(open.isAutoWidth());
            assertFalse(open.isResizable());
            assertEquals(0, open.getFlexGrow());
            assertTrue(grid.getColumns().stream().allMatch(column -> column.getTextAlign() == ColumnTextAlign.START));

            var currentDelay = grid.getColumnByKey("currentDelay").getPartNameGenerator();
            assertEquals("delay-late", currentDelay.apply(TripRow.stub(1).withCurrentDelay(120)));
            assertNull(currentDelay.apply(TripRow.stub(1)));

            assertEquals(3, grid.getHeaderRows().size(), "group, column headers and the inline filter row");
            var filters = grid.getHeaderRows().get(2);
            assertNotNull(filters.getCell(grid.getColumnByKey("feed")).getComponent(), "feed filter");
            assertNotNull(filters.getCell(grid.getColumnByKey("agency")).getComponent(), "agency filter");
            assertNotNull(filters.getCell(grid.getColumnByKey("routeId")).getComponent(), "route filter");
            assertNotNull(filters.getCell(grid.getColumnByKey("routeType")).getComponent(), "route-type filter");

            var groups = grid.getHeaderRows().getFirst();
            assertEquals(4, groups.getCells().size(), "three groups plus the ungrouped open column");
            assertEquals(
                    grid.getTranslation("column.group.trip"),
                    groups.getCell(grid.getColumnByKey("tripId")).getText());
            assertEquals(
                    grid.getTranslation("column.group.service"),
                    groups.getCell(grid.getColumnByKey("startDate")).getText());
            assertEquals(
                    grid.getTranslation("column.group.status"),
                    groups.getCell(grid.getColumnByKey("lastSeenAt")).getText());
        } finally {
            UI.setCurrent(null);
        }
    }
}
