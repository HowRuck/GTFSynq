package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.signals.Signal;
import org.example.gtfsynq.ui.component.UiComponents;

/// A grid and the blurred loading overlay that covers it while it waits for its first page.
///
/// The overlay is a sibling of the grid, the way the live map's lock overlay is a sibling of the
/// map: the panel is the positioned ancestor, the grid fills it, and the overlay blurs whatever
/// the grid has rendered so far behind the shared loading indicator. It follows the grid's own
/// {@link LazyGrid#loading() loading signal}, so it lifts as soon as the first page lands and
/// stays away for scroll loads and polls, which keep cached rows on screen.
///
/// The panel takes the size the view gives it, exactly like the grid did before it was wrapped:
/// a flex grow in a layout, or a split pane's cell.
public class GridLoadingPanel extends Div {

    /// @param grid the fetching grid to cover
    /// @param loading the grid's loading signal; the overlay is visible while it is true
    public GridLoadingPanel(Grid<?> grid, Signal<Boolean> loading) {
        var overlay = new Div(UiComponents.loadingIndicator(this, "grid.loading"));
        overlay.addClassName("grid-loading-overlay");
        overlay.bindVisible(loading);

        // The panel is the positioned ancestor the overlay needs, and a column flex container so
        // the grid takes the height the view gives the panel instead of its own content height.
        // It also takes over the sizing contract the grid had as a direct child: the console
        // layouts do not stretch their children, so the panel needs the full width itself, and a
        // plain div's automatic minimum height would let a tall grid grow the page instead of
        // scrolling inside the grid, where vaadin-grid's own overflow used to zero it.
        getStyle()
                .set("position", "relative")
                .set("display", "flex")
                .set("flexDirection", "column")
                .set("minHeight", "0");
        setWidthFull();
        grid.setWidthFull();
        grid.getElement().getStyle().set("flex", "1").set("minHeight", "0");

        add(grid, overlay);
    }
}
