package org.example.gtfsynq.ui.component;

import static org.assertj.core.api.Assertions.*;

import com.google.protobuf.Timestamp;
import com.vaadin.flow.component.ClickEvent;
import com.vaadin.flow.component.ComponentUtil;
import com.vaadin.flow.component.badge.Badge;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.Span;
import org.example.gtfsynq.shared.protocol.query.IngestionStage;
import org.example.gtfsynq.shared.protocol.query.StaticFeed;
import org.example.gtfsynq.shared.protocol.query.ValidationSample;
import org.example.gtfsynq.ui.component.grid.ValidationSamplesGrid;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.Test;

/// The ingestion status cell: a finished run whose badge opens the validation detail dialog
/// carries that badge as the icon of a tertiary button, so activation is a real button's click
/// and keyboard handling instead of listeners hand-rolled on the badge element. A run without
/// retained samples keeps its plain badge. An opened dialog auto-adds itself to the UI on the
/// next client response, which a browserless test never runs, so the dialog itself is asserted
/// through {@link UiComponents#validationDialog} rather than through the UI's children.
class UiComponentsTest {

    @Test
    void failedRunWithSamplesShowsBadgeInsideButtonWithAClickListener() {
        try (var ui = new TestUi()) {
            var context = ui.show(new Span());
            var component = ui.show(UiComponents.ingestionStatus(context, finishedRun("failed", 1)));

            assertThat(component).isInstanceOf(Button.class);
            var button = (Button) component;
            assertThat(button.getIcon()).isInstanceOf(Badge.class);
            assertThat(button.getIcon().getElement().getAttribute("theme")).contains("error");
            assertThat(ComponentUtil.hasEventListener(button, ClickEvent.class))
                    .as("activation sits on the button's click listener, not on raw element listeners")
                    .isTrue();
        }
    }

    @Test
    void acceptedRunWithFindingsShowsWarningBadgeInsideButton() {
        try (var ui = new TestUi()) {
            var context = ui.show(new Span());
            var feed = finishedRun("loaded", 1).toBuilder()
                    .setValidationWarnings(3)
                    .build();
            var component = ui.show(UiComponents.ingestionStatus(context, feed));

            assertThat(component).isInstanceOf(Button.class);
            var badge = (Badge) ((Button) component).getIcon();
            assertThat(badge.getElement().getAttribute("theme")).contains("warning");
        }
    }

    @Test
    void runWithoutSamplesStaysAPlainBadge() {
        try (var ui = new TestUi()) {
            var context = ui.show(new Span());
            var component = ui.show(UiComponents.ingestionStatus(context, finishedRun("failed", 0)));

            assertThat(component).isExactlyInstanceOf(Badge.class);
        }
    }

    @Test
    void validationDialogOpensWithTheSamplesGrid() {
        try (var ui = new TestUi()) {
            var context = ui.show(new Span());
            var dialog = UiComponents.validationDialog(context, finishedRun("failed", 1));

            assertThat(dialog.isOpened()).isFalse();
            dialog.open();
            assertThat(dialog.isOpened()).as("open() marks the dialog opened").isTrue();
            assertThat(dialog.getChildren().anyMatch(ValidationSamplesGrid.class::isInstance))
                    .as("the dialog lists the retained samples")
                    .isTrue();
        }
    }

    private static StaticFeed finishedRun(String outcome, int samples) {
        var feed = StaticFeed.newBuilder()
                .setFeedId("gtfs-de")
                .setIngestionStage(IngestionStage.INGESTION_STAGE_PERSISTING)
                .setIngestionFinishedAt(
                        Timestamp.newBuilder().setSeconds(1_763_000_000).build())
                .setIngestionOutcome(outcome);
        for (var i = 0; i < samples; i++) {
            feed.addValidationSamples(
                    ValidationSample.newBuilder().setMessage("sample " + i).build());
        }
        return feed.build();
    }
}
