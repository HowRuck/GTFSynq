package org.example.gtfsynq.ui.component.metrics;

import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.signals.Signal;
import org.example.gtfsynq.ui.format.UiFormat;

/// A compact summary card above the metrics charts: the panel's title, its latest value and a
/// detail line — the unit for a chart panel, a share or range note for a funnel card.
///
/// The look matches the overview's KPI cards through the shared `stat-*` styles, but the value is
/// a single formatted text because metrics can be fractional rates as well as counts and bytes.
public class MetricStatCard extends Card {

    private final Span value = new Span(UiFormat.NOT_AVAILABLE);

    private final Span detail;

    public MetricStatCard(String label, String unit) {
        var title = new Span(label);
        title.addClassName("stat-label");
        value.addClassName("stat-value");
        detail = new Span(unit);
        detail.addClassName("stat-detail");

        var content = new VerticalLayout(title, value, detail);
        content.setPadding(false);
        content.setSpacing(false);
        add(content);
    }

    /// Binds the card's formatted value; the span follows the signal while the card is attached.
    public void bindValue(Signal<String> text) {
        value.bindText(text);
    }

    /// Binds the card's detail line; the span follows the signal while the card is attached.
    public void bindDetail(Signal<String> text) {
        detail.bindText(text);
    }
}
