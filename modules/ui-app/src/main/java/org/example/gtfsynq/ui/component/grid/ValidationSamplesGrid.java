package org.example.gtfsynq.ui.component.grid;

import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.combobox.ComboBoxVariant;
import com.vaadin.flow.component.grid.HeaderRow;
import com.vaadin.flow.data.provider.ListDataProvider;
import java.util.List;
import java.util.TreeSet;
import org.example.gtfsynq.shared.protocol.query.ValidationSample;
import org.example.gtfsynq.ui.support.Translations;

/// The retained validation samples of a feed's latest ingestion run, one row per sample, shown
/// in the validation detail dialog. The grid is as tall as its rows; the dialog's content area
/// scrolls when a run retained many samples.
///
/// A header row above the column headers carries a type and a severity filter, so an operator
/// can narrow a noisy run to one rule category or to warnings only. The filter options are
/// derived from the samples actually present, so a clean run shows no empty filter choices.
public class ValidationSamplesGrid extends ConsoleGrid<ValidationSample> {

    public ValidationSamplesGrid(List<ValidationSample> samples) {
        super(Columns::validationSamples);
        // File, line and field size to their content and never grow. Type and severity carry a
        // filter combo box in the header row, so they get a fixed width the filter stays usable
        // at. The message column takes all remaining width; its full text stays available as the
        // cell tooltip.
        for (var key : List.of("file", "line", "field")) {
            getColumnByKey(key).setFlexGrow(0);
        }
        getColumnByKey("type").setFlexGrow(0).setAutoWidth(false).setWidth("14em");
        getColumnByKey("severity").setFlexGrow(0).setAutoWidth(false).setWidth("10em");
        getColumnByKey("message").setAutoWidth(false).setFlexGrow(1);
        setAllRowsVisible(true);

        var dataProvider = new ListDataProvider<>(samples);
        setDataProvider(dataProvider);
        addFilterRow(dataProvider, samples);
    }

    /// Adds a header row with type and severity combo boxes that filter the grid's data provider.
    private void addFilterRow(ListDataProvider<ValidationSample> dataProvider, List<ValidationSample> samples) {
        HeaderRow filterRow = appendHeaderRow();

        var typeFilter = new ComboBox<String>();
        typeFilter.setPlaceholder(getTranslation("filter.validationType.placeholder"));
        typeFilter.setClearButtonVisible(true);
        typeFilter.setAllowCustomValue(false);
        typeFilter.setWidthFull();
        typeFilter.addThemeVariants(ComboBoxVariant.SMALL);
        typeFilter.setItems(distinctTypes(samples));

        var severityFilter = new ComboBox<String>();
        severityFilter.setPlaceholder(getTranslation("filter.validationSeverity.placeholder"));
        severityFilter.setClearButtonVisible(true);
        severityFilter.setAllowCustomValue(false);
        severityFilter.setWidthFull();
        severityFilter.addThemeVariants(ComboBoxVariant.SMALL);
        severityFilter.setItems(distinctSeverities(samples));
        severityFilter.setItemLabelGenerator(
                severity -> Translations.of(this, "filter.validationSeverity." + severity));

        // Each listener reads both current values, so changing one filter never clears the other.
        typeFilter.addValueChangeListener(
                event -> applyFilters(dataProvider, typeFilter.getValue(), severityFilter.getValue()));
        severityFilter.addValueChangeListener(
                event -> applyFilters(dataProvider, typeFilter.getValue(), severityFilter.getValue()));

        filterRow.getCell(getColumnByKey("type")).setComponent(typeFilter);
        filterRow.getCell(getColumnByKey("severity")).setComponent(severityFilter);
    }

    private void applyFilters(ListDataProvider<ValidationSample> dataProvider, String type, String severity) {
        dataProvider.setFilter(sample -> {
            if (type != null && !type.isBlank() && !type.equals(sample.getType())) {
                return false;
            }
            if (severity != null && !severity.isBlank() && !severity.equals(sample.getSeverity())) {
                return false;
            }
            return true;
        });
    }

    private static List<String> distinctTypes(List<ValidationSample> samples) {
        var types = new TreeSet<String>();
        for (var sample : samples) {
            if (!sample.getType().isBlank()) {
                types.add(sample.getType());
            }
        }
        return List.copyOf(types);
    }

    private static List<String> distinctSeverities(List<ValidationSample> samples) {
        var severities = new TreeSet<String>();
        for (var sample : samples) {
            if (!sample.getSeverity().isBlank()) {
                severities.add(sample.getSeverity());
            }
        }
        return List.copyOf(severities);
    }
}
