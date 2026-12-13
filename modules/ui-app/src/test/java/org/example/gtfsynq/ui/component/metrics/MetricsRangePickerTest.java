package org.example.gtfsynq.ui.component.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

            assertEquals(OPENING_RANGE, picker.range(), "the control shows the range the screen already loads");
            assertEquals(
                    MetricsRangePicker.Choice.LAST_HOUR,
                    picker.presetSelect().getValue(),
                    "and names it as the preset it is");
            assertFalse(picker.customVisible(), "the two instants stay hidden until they are needed");
        }

        assertTrue(reported.isEmpty(), "opening the screen is not a change the user made");
    }

    @Test
    void pickingAPresetReportsItsSpanAndHidesTheInstants() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));

            picker.presetSelect().setValue(MetricsRangePicker.Choice.LAST_7_DAYS);

            assertEquals(List.of(MetricRange.last(Duration.ofDays(7))), reported, "a preset is a rolling week");
            assertEquals(MetricRange.last(Duration.ofDays(7)), picker.range());
            assertFalse(picker.customVisible());
        }
    }

    @Test
    void theCustomEntryRevealsTheInstantsPrefilledWithTheWindowOnScreen() {
        var reported = new ArrayList<MetricRange>();

        try (var ui = new TestUi()) {
            var picker = ui.show(new MetricsRangePicker(OPENING_RANGE, reported::add));

            picker.presetSelect().setValue(MetricsRangePicker.Choice.CUSTOM);

            assertTrue(picker.customVisible(), "a custom range needs the two fields");
            var edited = assertInstanceOf(
                    MetricRange.Between.class, reported.getLast(), "the pickers report what they show");
            assertEquals(Duration.ofHours(1), Duration.between(edited.start(), edited.end()));
            assertEquals(local(edited.start()), picker.fromField().getValue(), "the first field holds its start");
            assertEquals(local(edited.end()), picker.toField().getValue(), "the second field holds its end");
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

            var window = assertInstanceOf(MetricRange.Between.class, reported.getLast())
                    .resolve(Instant.EPOCH);
            assertEquals(from.atZone(UiFormat.displayZone()).toInstant(), window.start());
            assertEquals(to.atZone(UiFormat.displayZone()).toInstant(), window.end());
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

            assertTrue(picker.toField().isInvalid(), "the end is what the user has to move");
            assertEquals(reportsBeforeTheEdit, reported.size(), "a window that ends before it starts is not loaded");
        }
    }

    private static LocalDateTime local(Instant instant) {
        return LocalDateTime.ofInstant(instant, UiFormat.displayZone());
    }
}
