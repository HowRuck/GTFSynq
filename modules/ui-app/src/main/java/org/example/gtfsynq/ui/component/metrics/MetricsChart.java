package org.example.gtfsynq.ui.component.metrics;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.dependency.JsModule;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment;
import com.vaadin.flow.component.orderedlayout.FlexComponent.JustifyContentMode;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.progressbar.ProgressBar;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import org.example.gtfsynq.ui.data.MetricSource.Point;
import org.example.gtfsynq.ui.data.MetricSource.Series;
import org.example.gtfsynq.ui.format.UiFormat;
import software.xdev.vaadin.chartjs.ChartContainer;
import tools.jackson.databind.ObjectMapper;

/// A Chart.js line chart fed from VictoriaMetrics range-query series.
///
/// The payload is built with Jackson's tree model rather than a POJO: the chart model library
/// serialises POJOs reflectively, which would need reflection registrations in the native image.
///
/// Chart.js draws on a canvas, so it cannot inherit CSS custom properties. The defaults for
/// text, grid, tick and font are applied by {@code metrics/metrics-chart-theme.ts}, which resolves them
/// from the Aura theme tokens before a chart is built and refreshes them when the browser
/// switches between light and dark. Series colours name Aura palette tokens for the same reason;
/// that module also resolves them, and repaints when the colour scheme changes.
@JsModule("./metrics/metrics-chart-theme.ts")
public class MetricsChart extends ChartContainer {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final DateTimeFormatter TIME_OF_DAY = DateTimeFormatter.ofPattern("HH:mm");

    /// The axis of a window longer than a day: "22:15" comes round every day, so a two-day chart
    /// would read as the same hour twice.
    private static final DateTimeFormatter DATE_AND_TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm");

    /// The Aura palette tokens that colour the series inside one panel, in series order. A series
    /// names its token instead of a colour: Chart.js paints a canvas and cannot read CSS custom
    /// properties, so {@code metrics/metrics-chart-theme.ts} resolves the token to the colour the theme
    /// paints, in whichever light or dark scheme is active. The {@code -text} variants are Aura's
    /// contrast-adjusted palette, which keeps every line legible on both chart backgrounds.
    private static final List<String> SERIES_TOKENS = List.of(
            "var(--aura-blue-text)",
            "var(--aura-green-text)",
            "var(--aura-orange-text)",
            "var(--aura-red-text)",
            "var(--aura-purple-text)",
            "var(--aura-yellow-text)");

    public MetricsChart() {
        setWidthFull();
        setHeight("16rem");
    }

    /// Draws one line per series, aligned on their timestamps.
    public void show(List<Series> series) {
        showChart(payload(series));
    }

    /// Builds the chart through {@link ChartControlJs} instead of the wrapper's string-formatted
    /// JavaScript, which the strict Content Security Policy refuses to compile. The wrapper's
    /// own {@code chartControlFunc.js} still builds the chart; {@code metrics/chart-control.ts} calls it.
    @Override
    public void showChart(String payloadJson) {
        clear(true);
        getChartJSDiv().setVisible(true);
        getUI().ifPresent(ui -> ui.getPage()
                .executeModuleJs(ChartControlJs.class)
                .buildChart(getChartJSDivId(), getChartJSDivId() + "Canvas", payloadJson));
    }

    @Override
    protected void tryDestroyChart() {
        getUI().ifPresent(ui ->
                ui.getPage().executeModuleJs(ChartControlJs.class).tryDestroyChart(getChartJSDivId() + "Canvas"));
    }

    @Override
    public void showLoading() {
        var progress = new ProgressBar();
        progress.setIndeterminate(true);
        progress.setWidth("2.5rem");
        var label = new Span(getTranslation("metrics.loading"));
        label.addClassName("metrics-chart-state-detail");
        showState("metrics-chart-state-loading", progress, label);
    }

    @Override
    public void showFailed(String errorMsg) {
        var icon = VaadinIcon.EXCLAMATION_CIRCLE.create();
        icon.addClassName("metrics-chart-state-icon");
        var title = new Span(getTranslation("metrics.error.title"));
        title.addClassName("metrics-chart-state-title");
        var detail = new Span(errorMsg);
        detail.addClassName("metrics-chart-state-detail");
        showState("metrics-chart-state-error", icon, title, detail);
    }

    /// Replaces the chart with a neutral message instead of the error styling.
    public void showEmpty(String message) {
        var icon = VaadinIcon.INFO_CIRCLE.create();
        icon.addClassName("metrics-chart-state-icon");
        var detail = new Span(message);
        detail.addClassName("metrics-chart-state-detail");
        showState("metrics-chart-state-empty", icon, detail);
    }

    /// The Chart.js configuration for the given series; package-private for tests.
    static String payload(List<Series> series) {
        var timestamps = series.stream()
                .flatMap(entry -> entry.points().stream())
                .map(Point::timestamp)
                .distinct()
                .sorted()
                .toList();

        var zone = UiFormat.displayZone();
        var format = axisFormat(spanOf(timestamps));

        var root = MAPPER.createObjectNode();
        root.put("type", "line");

        var data = root.putObject("data");
        var labels = data.putArray("labels");
        timestamps.forEach(timestamp -> labels.add(format.format(timestamp.atZone(zone))));

        var datasets = data.putArray("datasets");
        var singleSeries = series.size() == 1;
        for (var index = 0; index < series.size(); index++) {
            var entry = series.get(index);
            var byTimestamp = new HashMap<Instant, Double>();
            entry.points().forEach(point -> byTimestamp.put(point.timestamp(), point.value()));

            var dataset = datasets.addObject();
            dataset.put("label", entry.name());
            var values = dataset.putArray("data");
            for (var timestamp : timestamps) {
                var value = byTimestamp.get(timestamp);
                if (value == null || !Double.isFinite(value)) {
                    values.addNull();
                } else {
                    values.add(value);
                }
            }

            var color = SERIES_TOKENS.get(index % SERIES_TOKENS.size());
            dataset.put("borderColor", color);
            dataset.put("backgroundColor", color);
            dataset.put("pointBackgroundColor", color);
            dataset.put("pointBorderColor", color);
            dataset.put("pointRadius", 0);
            dataset.put("pointHoverRadius", 4);
            dataset.put("borderWidth", 2);
            dataset.put("tension", 0.3);
            dataset.put("fill", singleSeries);
        }

        // Everything else stays at the Chart.js defaults; only the fixed card height needs the
        // aspect ratio turned off so the chart follows the container instead of its width.
        var options = root.putObject("options");
        options.put("maintainAspectRatio", false);
        options.putObject("interaction").put("mode", "index").put("intersect", false);

        return MAPPER.writeValueAsString(root);
    }

    /// The label format a window needs: the time of day for a day or less, the date as well for
    /// anything longer.
    static DateTimeFormatter axisFormat(Duration span) {
        return span.compareTo(Duration.ofDays(1)) >= 0 ? DATE_AND_TIME : TIME_OF_DAY;
    }

    /// How much time the drawn points cover; empty series have no span to speak of.
    private static Duration spanOf(List<Instant> timestamps) {
        return timestamps.size() < 2 ? Duration.ZERO : Duration.between(timestamps.getFirst(), timestamps.getLast());
    }

    private void showState(String variant, Component... content) {
        clear();
        var layout = new VerticalLayout(content);
        layout.setPadding(false);
        layout.setSpacing(false);
        layout.setSizeFull();
        layout.setAlignItems(Alignment.CENTER);
        layout.setJustifyContentMode(JustifyContentMode.CENTER);
        layout.addClassName("metrics-chart-state");
        layout.addClassName(variant);
        add(layout);
    }
}
