package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.provider.SortDirection;
import java.util.List;
import org.example.gtfsynq.ui.data.PagedResult;
import org.junit.jupiter.api.Test;

/// Guards the one sizing contract every console table shares: the same theme and the same column
/// sizing. Row height and font size are not asserted here because the tables never set them; leaving
/// them to Aura is what keeps the tables identical.
class ConsoleGridTest {

    @Test
    void everyTableSharesOneSizingContract() {
        UI.setCurrent(new UI());
        try {
            assertConsoleSizing(lazyGrid());
            assertConsoleSizing(new LiveUpdatesGrid(TestTripSource.EMPTY, "lastSeenAt", SortDirection.DESCENDING));
        } finally {
            UI.setCurrent(null);
        }
    }

    private static void assertConsoleSizing(Grid<?> grid) {
        assertThat(grid.getThemeNames()).as("every table uses the same theme").containsExactlyInAnyOrder("row-stripes");

        var dataColumns = grid.getColumns().stream()
                .filter(column -> !"open".equals(column.getKey()))
                .toList();
        assertThat(dataColumns.stream().allMatch(Grid.Column::isAutoWidth)).isTrue();
        assertThat(dataColumns.stream().allMatch(Grid.Column::isResizable)).isTrue();
        assertThat(dataColumns.stream().allMatch(column -> column.getFlexGrow() == 1))
                .isTrue();
    }

    private static GtfsLazyGrid<String> lazyGrid() {
        return new GtfsLazyGrid<>(
                query -> new PagedResult<String>(List.of(), 0),
                "value",
                SortDirection.ASCENDING,
                grid -> grid.addColumn(value -> value).setKey("value").setSortable(true));
    }
}
