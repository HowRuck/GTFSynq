package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import java.util.function.Consumer;

/**
 * Shared configuration for every console table.
 *
 * <p>Row height, cell padding and cell font size are left to the Aura theme on purpose: Aura has no
 * dense grid variant ({@link GridVariant#LUMO_COMPACT} is Lumo-only), so the only way to change
 * density is a per-table override, which would make one table the odd one out. Sharing the column
 * sizing and the row striping here keeps the tables structurally identical as well.
 *
 * <p>Component cell content must stay within one text line. A widget taller than the line box
 * (for example a default small button at 30px) raises that row above Aura's text row and makes the
 * table visibly denser or looser than its neighbours. Size such controls with
 * {@code --aura-line-height-m} and extend the hit area with a pseudo-element instead;
 * {@code .live-trip-open} in {@code styles.css} is the worked example.
 */
abstract class ConsoleGrid<T> extends Grid<T> {

    ConsoleGrid(Consumer<Grid<T>> columnConfigurer) {
        setWidthFull();
        setMultiSort(false);
        setSelectionMode(SelectionMode.NONE);
        addThemeVariants(GridVariant.ROW_STRIPES);
        columnConfigurer.accept(this);
        sizeColumnsToContent();
    }

    /** Sizes each column to its content, then lets the columns share any remaining width. */
    private void sizeColumnsToContent() {
        getColumns().forEach(column -> column.setAutoWidth(true).setFlexGrow(1).setResizable(true));
    }
}
