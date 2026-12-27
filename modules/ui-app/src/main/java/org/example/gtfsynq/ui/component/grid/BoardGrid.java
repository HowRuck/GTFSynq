package org.example.gtfsynq.ui.component.grid;

import org.example.gtfsynq.ui.data.StationBoardRow;

/// The station board as a flat table: one live prediction per row, earliest first.
///
/// A board is one bounded list rather than a page — the window and the row limit bound it — so
/// the grid takes the whole list at once and the view replaces it on every load.
public class BoardGrid extends ConsoleGrid<StationBoardRow> {

    public BoardGrid() {
        super(Columns::stationBoard);
    }
}
