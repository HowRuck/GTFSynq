package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.signals.local.ValueSignal;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.Test;

/// The panel's side of the loading overlay: it wraps the grid as its first child, and the blurred
/// overlay follows the grid's loading signal while the panel is attached.
class GridLoadingPanelTest {

    @Test
    void theOverlayFollowsTheLoadingSignal() {
        var loading = new ValueSignal<>(true);
        var panel = panel(loading);

        try (var ui = new TestUi()) {
            ui.show(panel);
            var overlay = overlay(panel);

            assertThat(overlay.isVisible())
                    .as("the signal starts true, so the overlay covers the grid")
                    .isTrue();

            loading.set(false);
            assertThat(overlay.isVisible())
                    .as("the first page lifts the overlay")
                    .isFalse();

            loading.set(true);
            assertThat(overlay.isVisible()).as("a filter change brings it back").isTrue();
        }
    }

    @Test
    void thePanelWrapsTheGridAndLeavesItsSizingToTheView() {
        var panel = panel(new ValueSignal<>(false));

        try (var ui = new TestUi()) {
            ui.show(panel);

            assertThat(panel.getChildren().findFirst().orElseThrow()).isSameAs(grid(panel));
            assertThat(grid(panel).getElement().getStyle().get("flex"))
                    .as("the grid fills the height the view gives the panel")
                    .isEqualTo("1");
        }
    }

    private static Grid<?> grid(GridLoadingPanel panel) {
        return (Grid<?>) panel.getChildren().findFirst().orElseThrow();
    }

    private static com.vaadin.flow.component.Component overlay(GridLoadingPanel panel) {
        return panel.getChildren()
                .filter(component -> component.getElement().getClassList().contains("grid-loading-overlay"))
                .findFirst()
                .orElseThrow();
    }

    /// Builds the panel the way a view constructor does: a bare UI current covers the loading
    /// indicator's translation lookup, and the binding goes live when the panel is shown.
    private static GridLoadingPanel panel(ValueSignal<Boolean> loading) {
        UI.setCurrent(new UI());
        try {
            var grid = new Grid<String>();
            grid.addColumn(value -> value).setKey("value");
            return new GridLoadingPanel(grid, loading);
        } finally {
            UI.setCurrent(null);
        }
    }
}
