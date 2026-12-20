package org.example.gtfsynq.ui.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.html.Div;
import java.util.List;
import org.example.gtfsynq.ui.client.MetricsClient;
import org.example.gtfsynq.ui.component.metrics.MetricStatCard;
import org.example.gtfsynq.ui.component.metrics.MetricsChart;
import org.example.gtfsynq.ui.component.metrics.MetricsRangePicker;
import org.example.gtfsynq.ui.support.TestUi;
import org.example.gtfsynq.ui.viewmodel.MetricsViewModel;
import org.junit.jupiter.api.Test;

/// The expand overlay of the metrics view: every card's header carries an icon button that opens
/// the panel's chart in a large dialog.
class MetricsViewTest {

    @Test
    void everyCardHasAnExpandButtonWithAnAccessibleName() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));

            assertEquals(cards(view).size(), view.overlays.size(), "one overlay per card");
            for (var card : cards(view)) {
                var expand = assertInstanceOf(Button.class, card.getHeaderSuffix());
                var label = expand.getAriaLabel();
                assertTrue(label.isPresent() && !label.get().isBlank(), "an icon-only button needs an accessible name");
            }
        }
    }

    @Test
    void clickingExpandOpensThePanelChartInAnOverlayDialog() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));
            var card = cards(view).get(0);

            assertInstanceOf(Button.class, card.getHeaderSuffix()).click();

            var dialog = view.overlays.get(0);
            assertTrue(dialog.isOpened(), "the overlay opens on click");
            assertEquals(card.getTitleAsText(), dialog.getHeaderTitle(), "the overlay is titled like its card");
            assertTrue(dialog.getChildren().anyMatch(MetricsChart.class::isInstance), "the overlay holds a chart");
            assertFalse(view.overlays.get(1).isOpened(), "the other panels stay closed");
        }
    }

    @Test
    void theOverlayHeaderCarriesACloseButton() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));
            assertInstanceOf(Button.class, cards(view).get(0).getHeaderSuffix()).click();

            var dialog = view.overlays.get(0);
            var close = dialog.getHeader()
                    .getElement()
                    .getChildren()
                    .filter(element -> "vaadin-button".equals(element.getTag()))
                    .findFirst()
                    .flatMap(element -> element.getComponent().map(Button.class::cast))
                    .orElseThrow();
            assertTrue(close.getAriaLabel().isPresent(), "an icon-only button needs an accessible name");
            assertEquals(2, dialog.getHeadingLevel(), "the overlay title sits below the view's page title");

            close.click();
            assertFalse(dialog.isOpened(), "the close button closes the overlay");
        }
    }

    @Test
    void theHeaderCarriesTheRangeOnItsOpeningWindow() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));

            var picker = view.getChildren()
                    .flatMap(Component::getChildren)
                    .filter(MetricsRangePicker.class::isInstance)
                    .map(MetricsRangePicker.class::cast)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the header offers a range to pick"));

            assertEquals(MetricsViewModel.DEFAULT_RANGE, picker.range(), "and opens on the hour the screen loads");
            assertFalse(picker.customVisible(), "the two instants of a custom range stay hidden until picked");
        }
    }

    @Test
    void everyPanelHasAStatCardInARowAboveTheCharts() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));
            var children = view.getChildren().toList();
            var stats = children.stream()
                    .filter(Div.class::isInstance)
                    .map(Div.class::cast)
                    .filter(div -> div.hasClassName("metrics-stats"))
                    .findFirst()
                    .orElseThrow();
            var grid = children.stream()
                    .filter(Div.class::isInstance)
                    .map(Div.class::cast)
                    .filter(div -> div.hasClassName("metrics-grid"))
                    .findFirst()
                    .orElseThrow();

            assertTrue(children.indexOf(stats) < children.indexOf(grid), "the stats row comes before the charts");
            assertEquals((long) cards(view).size(), stats.getChildren().count(), "one stat card per chart");
            assertTrue(stats.getChildren().allMatch(MetricStatCard.class::isInstance));
        }
    }

    @Test
    void theFunnelShowsOneCardPerStageAndKind() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));

            var funnel = view.getChildren()
                    .filter(Div.class::isInstance)
                    .map(Div.class::cast)
                    .filter(div -> div.hasClassName("metrics-funnel"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the view offers a deduplication funnel"));

            var groups = funnel.getChildren()
                    .filter(Div.class::isInstance)
                    .map(Div.class::cast)
                    .filter(div -> div.hasClassName("metrics-funnel-cards"))
                    .toList();
            assertEquals(2, groups.size(), "one card row per live kind");
            for (var group : groups) {
                assertEquals(4, group.getChildren().count(), "one card per deduplication stage");
                assertTrue(group.getChildren().allMatch(MetricStatCard.class::isInstance));
            }
        }
    }

    private static List<Card> cards(MetricsView view) {
        return view.getChildren()
                .filter(Div.class::isInstance)
                .map(Div.class::cast)
                .filter(div -> div.hasClassName("metrics-grid"))
                .flatMap(div -> div.getChildren().map(Card.class::cast))
                .toList();
    }
}
