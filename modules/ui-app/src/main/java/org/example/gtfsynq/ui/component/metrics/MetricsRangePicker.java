package org.example.gtfsynq.ui.component.metrics;

import com.vaadin.flow.component.datetimepicker.DateTimePicker;
import com.vaadin.flow.component.datetimepicker.DateTimePickerVariant;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.select.SelectVariant;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Consumer;
import org.example.gtfsynq.ui.data.MetricRange;
import org.example.gtfsynq.ui.data.MetricWindow;
import org.example.gtfsynq.ui.format.UiFormat;

/// The metrics range bar: a rolling preset to pick, and the two instants a custom range needs.
///
/// A preset resolves against the clock at every load, so "last hour" still means the hour before the
/// refresh. Picking [Choice#CUSTOM] reveals two date-and-time fields, prefilled with the window that
/// is showing, so a custom range starts from what the user sees instead of from empty fields; the
/// range is reported as soon as both ends name a window of positive length.
///
/// The control reports through a `Consumer` and knows nothing of the screen that owns it: a component
/// takes values from `ui.data` and gives one back, and the view decides what a change means.
public class MetricsRangePicker extends HorizontalLayout {

    /// The entries of the range select, shortest first. Every preset is a rolling span; the custom
    /// entry has none and reveals the two pickers instead. Package-private so the component's test can
    /// pick an entry without a browser.
    enum Choice {
        LAST_15_MINUTES("metrics.range.last15Minutes", Duration.ofMinutes(15)),
        LAST_HOUR("metrics.range.lastHour", Duration.ofHours(1)),
        LAST_6_HOURS("metrics.range.last6Hours", Duration.ofHours(6)),
        LAST_24_HOURS("metrics.range.last24Hours", Duration.ofHours(24)),
        LAST_7_DAYS("metrics.range.last7Days", Duration.ofDays(7)),
        LAST_30_DAYS("metrics.range.last30Days", Duration.ofDays(30)),
        CUSTOM("metrics.range.custom");

        private final String labelKey;

        private final Optional<Duration> span;

        Choice(String labelKey, Duration span) {
            this(labelKey, Optional.of(span));
        }

        Choice(String labelKey) {
            this(labelKey, Optional.empty());
        }

        private Choice(String labelKey, Optional<Duration> span) {
            this.labelKey = labelKey;
            this.span = span;
        }

        /// The rolling span this entry asks for; empty for the custom entry.
        private Optional<Duration> span() {
            return span;
        }

        /// The entry for a rolling span, or the custom one when no preset has that length.
        private static Choice of(Duration span) {
            for (var choice : values()) {
                if (choice.span.filter(span::equals).isPresent()) {
                    return choice;
                }
            }
            return CUSTOM;
        }
    }

    private final Consumer<MetricRange> onChange;

    private final Select<Choice> presets = new Select<>();

    private final DateTimePicker from = new DateTimePicker();

    private final DateTimePicker to = new DateTimePicker();

    private final HorizontalLayout custom = new HorizontalLayout(from, to);

    /// The range the pickers last reported, so a switch to the custom entry can start there.
    private MetricRange shown;

    /// Set while the control writes its own fields, so the listeners do not report what they are
    /// being told.
    private boolean echoing;

    /// @param initial the range the screen opens with
    /// @param onChange what to do when the user picks another one; never called for `initial`
    public MetricsRangePicker(MetricRange initial, Consumer<MetricRange> onChange) {
        this.onChange = onChange;
        this.shown = initial;

        presets.setLabel(getTranslation("metrics.range"));
        presets.setItems(Choice.values());
        presets.setItemLabelGenerator(choice -> getTranslation(choice.labelKey));
        presets.setWidth("13rem");
        presets.addThemeVariants(SelectVariant.SMALL);
        presets.addValueChangeListener(event -> {
            if (echoing || event.getValue() == null) {
                return;
            }
            choose(event.getValue());
        });

        from.setLabel(getTranslation("metrics.range.from"));
        to.setLabel(getTranslation("metrics.range.to"));
        for (var picker : new DateTimePicker[] {from, to}) {
            picker.setStep(Duration.ofMinutes(1));
            picker.setWidth("13rem");
            picker.addThemeVariants(DateTimePickerVariant.SMALL);
            picker.addValueChangeListener(_ -> reportCustom());
        }

        custom.setPadding(false);
        custom.setWrap(true);
        custom.setVisible(false);

        setPadding(false);
        setWrap(true);
        add(presets, custom);

        show(initial);
    }

    /// What the pickers currently stand for; the view reads it to build the first load.
    public MetricRange range() {
        return shown;
    }

    /// Whether the two instants are on screen, which they are only for a custom range.
    public boolean customVisible() {
        return custom.isVisible();
    }

    /// The preset select; package-private so the test can pick an entry as a user would.
    Select<Choice> presetSelect() {
        return presets;
    }

    /// The first instant of a custom range; package-private for the test that types into it.
    DateTimePicker fromField() {
        return from;
    }

    /// The last instant of a custom range; package-private for the test that types into it.
    DateTimePicker toField() {
        return to;
    }

    /// Puts the control on `range` without reporting it: the fields follow the state they were told.
    private void show(MetricRange range) {
        shown = range;
        echoing = true;
        try {
            if (range instanceof MetricRange.Last last) {
                var choice = Choice.of(last.span());
                presets.setValue(choice);
                custom.setVisible(choice == Choice.CUSTOM);
                fill(last.resolve(Instant.now()));
            } else if (range instanceof MetricRange.Between between) {
                presets.setValue(Choice.CUSTOM);
                custom.setVisible(true);
                fill(between.resolve(Instant.now()));
            }
        } finally {
            echoing = false;
        }
    }

    /// Applies the entry the user picked: a preset reports its span, the custom entry starts from the
    /// window that is showing and reports what the two fields say.
    private void choose(Choice choice) {
        var span = choice.span();
        if (span.isPresent()) {
            custom.setVisible(false);
            report(MetricRange.last(span.get()));
            return;
        }

        custom.setVisible(true);
        fill(shown.resolve(Instant.now()));
        reportCustom();
    }

    /// Reports the two fields when they name a window, and marks the end invalid when they do not.
    private void reportCustom() {
        if (echoing) {
            return;
        }
        var start = from.getValue();
        var end = to.getValue();
        if (start == null || end == null) {
            return;
        }
        if (!end.isAfter(start)) {
            to.setInvalid(true);
            to.setErrorMessage(getTranslation("metrics.range.invalid"));
            return;
        }

        to.setInvalid(false);
        var zone = UiFormat.displayZone();
        report(new MetricRange.Between(instant(start, zone), instant(end, zone)));
    }

    /// Shows the two ends of a window in the pickers.
    private void fill(MetricWindow window) {
        var zone = UiFormat.displayZone();
        var wasEchoing = echoing;
        echoing = true;
        try {
            from.setValue(local(window.start(), zone));
            to.setValue(local(window.end(), zone));
            to.setInvalid(false);
        } finally {
            echoing = wasEchoing;
        }
    }

    /// Remembers and reports a range the user picked; the screen loads it.
    private void report(MetricRange range) {
        shown = range;
        onChange.accept(range);
    }

    private static Instant instant(LocalDateTime value, ZoneId zone) {
        return value.atZone(zone).toInstant();
    }

    private static LocalDateTime local(Instant value, ZoneId zone) {
        return LocalDateTime.ofInstant(value, zone);
    }
}
