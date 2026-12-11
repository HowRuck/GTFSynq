package org.example.gtfsynq.ui.data;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/// What a chart panel and the navbar usage menu need from the metrics backend: whether it is
/// configured, and range queries over it.
///
/// The panels and the menu are components, so they talk to this port instead of the VictoriaMetrics
/// client that implements it. The series types live here too, because every one of those components
/// has to hold them.
public interface MetricSource {

    /// Whether a metrics backend is configured; without one, charts render a disabled state and the
    /// usage menu hides itself.
    boolean enabled();

    /// Runs a range query and returns one entry per resulting series.
    ///
    /// @param query PromQL/MetricsQL expression
    /// @param lookback how far back the window starts
    /// @param step resolution of the returned points
    List<Series> range(String query, Duration lookback, Duration step);

    /// One value at one instant.
    record Point(Instant timestamp, double value) {}

    /// One result series and the labels the backend returned for it.
    ///
    /// Queries aggregate with `sum by (...)`, so the grouping label is the series name the legend
    /// should show.
    record Series(Map<String, String> labels, List<Point> points) {

        private static final List<String> NAME_LABELS =
                List.of("outcome", "result", "type", "op", "consumergroup", "application");

        public String name() {
            for (var label : NAME_LABELS) {
                var value = labels.get(label);
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
            return labels.getOrDefault("__name__", "value");
        }
    }
}
