package org.example.gtfsynq.ui.view;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.html.Div;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.ui.client.MetricsClient;
import org.example.gtfsynq.ui.component.metrics.MetricStatCard;
import org.example.gtfsynq.ui.component.metrics.MetricsChart;
import org.example.gtfsynq.ui.component.metrics.MetricsRangePicker;
import org.example.gtfsynq.ui.data.MetricSource;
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

            assertThat(view.overlays.size())
                    .as("one overlay per card")
                    .isEqualTo(cards(view).size());
            for (var card : cards(view)) {
                assertThat(card.getHeaderSuffix()).isInstanceOf(Button.class);
                var expand = (Button) card.getHeaderSuffix();
                var label = expand.getAriaLabel();
                assertThat(label.isPresent() && !label.get().isBlank())
                        .as("an icon-only button needs an accessible name")
                        .isTrue();
            }
        }
    }

    @Test
    void clickingExpandOpensThePanelChartInAnOverlayDialog() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));
            var card = cards(view).get(0);

            assertThat(card.getHeaderSuffix()).isInstanceOf(Button.class);
            ((Button) card.getHeaderSuffix()).click();

            var dialog = view.overlays.get(0);
            assertThat(dialog.isOpened()).as("the overlay opens on click").isTrue();
            assertThat(dialog.getHeaderTitle())
                    .as("the overlay is titled like its card")
                    .isEqualTo(card.getTitleAsText());
            assertThat(dialog.getChildren().anyMatch(MetricsChart.class::isInstance))
                    .as("the overlay holds a chart")
                    .isTrue();
            assertThat(view.overlays.get(1).isOpened())
                    .as("the other panels stay closed")
                    .isFalse();
        }
    }

    @Test
    void theOverlayHeaderCarriesACloseButton() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));
            assertThat(cards(view).get(0).getHeaderSuffix()).isInstanceOf(Button.class);
            ((Button) cards(view).get(0).getHeaderSuffix()).click();

            var dialog = view.overlays.get(0);
            var close = dialog.getHeader()
                    .getElement()
                    .getChildren()
                    .filter(element -> "vaadin-button".equals(element.getTag()))
                    .findFirst()
                    .flatMap(element -> element.getComponent().map(Button.class::cast))
                    .orElseThrow();
            assertThat(close.getAriaLabel().isPresent())
                    .as("an icon-only button needs an accessible name")
                    .isTrue();
            assertThat(dialog.getHeadingLevel())
                    .as("the overlay title sits below the view's page title")
                    .isEqualTo(2);

            close.click();
            assertThat(dialog.isOpened())
                    .as("the close button closes the overlay")
                    .isFalse();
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

            assertThat(picker.range())
                    .as("and opens on the hour the screen loads")
                    .isEqualTo(MetricsViewModel.DEFAULT_RANGE);
            assertThat(picker.customVisible())
                    .as("the two instants of a custom range stay hidden until picked")
                    .isFalse();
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

            assertThat(children.indexOf(stats) < children.indexOf(grid))
                    .as("the stats row comes before the charts")
                    .isTrue();
            assertThat(stats.getChildren().count())
                    .as("one stat card per chart")
                    .isEqualTo((long) cards(view).size());
            assertThat(stats.getChildren().allMatch(MetricStatCard.class::isInstance))
                    .isTrue();
        }
    }

    @Test
    void addsSevenDatabasePanelsToTheExistingNine() {
        try (var ui = new TestUi()) {
            var view = ui.show(new MetricsView(new MetricsClient()));

            assertThat(cards(view)).hasSize(16);
        }
    }

    @Test
    void largestStorageSummaryUsesTheLargestRelationRatherThanTheSum() {
        var series = List.of(
                new MetricSource.Series(
                        Map.of("table_fqn", "public.smaller"), List.of(new MetricSource.Point(Instant.EPOCH, 10))),
                new MetricSource.Series(
                        Map.of("table_fqn", "public.largest"), List.of(new MetricSource.Point(Instant.EPOCH, 20))));

        assertThat(MetricsView.latestMaximum(series)).isEqualTo(20.0);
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
            assertThat(groups.size()).as("one card row per live kind").isEqualTo(2);
            for (var group : groups) {
                assertThat(group.getChildren().count())
                        .as("one card per deduplication stage")
                        .isEqualTo(4);
                assertThat(group.getChildren().allMatch(MetricStatCard.class::isInstance))
                        .isTrue();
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
