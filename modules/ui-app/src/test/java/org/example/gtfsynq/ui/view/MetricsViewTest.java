package org.example.gtfsynq.ui.view;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.html.Div;
import java.util.List;
import org.example.gtfsynq.ui.client.MetricsClient;
import org.example.gtfsynq.ui.component.metrics.MetricsChart;
import org.example.gtfsynq.ui.support.TestUi;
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

    private static List<Card> cards(MetricsView view) {
        return view.getChildren()
                .filter(Div.class::isInstance)
                .map(Div.class::cast)
                .filter(div -> div.hasClassName("metrics-grid"))
                .flatMap(div -> div.getChildren().map(Card.class::cast))
                .toList();
    }
}
