package org.example.gtfsynq.ui.component.metrics;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.example.gtfsynq.ui.data.MetricRange;
import org.example.gtfsynq.ui.format.UiFormat;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.Test;

/// The range bar's rules: a preset reports a rolling span, the custom entry reveals two prefilled
/// instants and reports what they say, and an end before the start is refused instead of loaded.
class MetricsRangePickerTest {

    private static final MetricRange OPENING_RANGE = MetricRange.last(Duration.ofHours(1));

    @Test
    void opensOnTheRangeItWasGivenWithoutAskingForIt() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));

            assertThat(picker.range())
                    .as("the control shows the range the screen already loads")
                    .isEqualTo(OPENING_RANGE);
            assertThat(picker.presetSelect().getValue())
                    .as("and names it as the preset it is")
                    .isEqualTo(MetricsRangePicker.Choice.LAST_HOUR);
            assertThat(picker.customVisible())
                    .as("the two instants stay hidden until they are needed")
                    .isFalse();
        }

        assertThat(reported.isEmpty())
                .as("opening the screen is not a change the user made")
                .isTrue();
    }

    @Test
    void pickingAPresetReportsItsSpanAndHidesTheInstants() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));

            picker.presetSelect().setValue(MetricsRangePicker.Choice.LAST_7_DAYS);

            assertThat(reported)
                    .as("a preset is a rolling week")
                    .isEqualTo(List.of(MetricRange.last(Duration.ofDays(7))));
            assertThat(picker.range()).isEqualTo(MetricRange.last(Duration.ofDays(7)));
            assertThat(picker.customVisible()).isFalse();
        }
    }

    @Test
    void theCustomEntryRevealsTheInstantsPrefilledWithTheWindowOnScreen() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));

            picker.presetSelect().setValue(MetricsRangePicker.Choice.CUSTOM);

            assertThat(picker.customVisible())
                    .as("a custom range needs the two fields")
                    .isTrue();
            assertThat(reported.getLast())
                    .as("the pickers report what they show")
                    .isInstanceOf(MetricRange.Between.class);
            var edited = (MetricRange.Between) reported.getLast();
            assertThat(Duration.between(edited.start(), edited.end())).isEqualTo(Duration.ofHours(1));
            assertThat(picker.fromField().getValue())
                    .as("the first field holds its start")
                    .isEqualTo(local(edited.start()));
            assertThat(picker.toField().getValue())
                    .as("the second field holds its end")
                    .isEqualTo(local(edited.end()));
        }
    }

    @Test
    void editingTheInstantsReportsTheWindowTheyName() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));
            picker.presetSelect().setValue(MetricsRangePicker.Choice.CUSTOM);

            var from = LocalDateTime.of(2026, 12, 1, 8, 0);
            var to = LocalDateTime.of(2026, 12, 2, 8, 0);
            picker.fromField().setValue(from);
            picker.toField().setValue(to);

            assertThat(reported.getLast()).isInstanceOf(MetricRange.Between.class);
            var window = ((MetricRange.Between) reported.getLast()).resolve(Instant.EPOCH);
            assertThat(window.start())
                    .isEqualTo(from.atZone(UiFormat.displayZone()).toInstant());
            assertThat(window.end()).isEqualTo(to.atZone(UiFormat.displayZone()).toInstant());
        }
    }

    @Test
    void anEndBeforeTheStartIsMarkedAndNotReported() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));
            picker.presetSelect().setValue(MetricsRangePicker.Choice.CUSTOM);
            var reportsBeforeTheEdit = reported.size();

            picker.toField().setValue(picker.fromField().getValue().minusHours(1));

            assertThat(picker.toField().isInvalid())
                    .as("the end is what the user has to move")
                    .isTrue();
            assertThat(reported.size())
                    .as("a window that ends before it starts is not loaded")
                    .isEqualTo(reportsBeforeTheEdit);
        }
    }

    private static LocalDateTime local(Instant instant) {
        return LocalDateTime.ofInstant(instant, UiFormat.displayZone());
    }
}
