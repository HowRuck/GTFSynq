package org.example.gtfsynq.ui.component.grid;

import java.util.List;
import org.example.gtfsynq.shared.protocol.query.ValidationSample;

/// The retained validation samples of a feed's latest ingestion run, one row per sample, shown
/// in the validation detail dialog. The grid is as tall as its rows; the dialog's content area
/// scrolls when a run retained many samples.
public class ValidationSamplesGrid extends ConsoleGrid<ValidationSample> {

    public ValidationSamplesGrid(List<ValidationSample> samples) {
        super(Columns::validationSamples);
        // File, line and field are short and stay at their content width; the message takes the
        // remaining width instead of sizing to its content, which would push the dialog into a
        // horizontal scrollbar. The full message stays available as the cell tooltip.
        for (var key : List.of("file", "line", "field")) {
            getColumnByKey(key).setFlexGrow(0);
        }
        getColumnByKey("message").setAutoWidth(false);
        setAllRowsVisible(true);
        setItems(samples);
    }
}
