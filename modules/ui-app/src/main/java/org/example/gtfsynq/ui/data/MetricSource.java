package org.example.gtfsynq.ui.data;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/// What a chart panel, a funnel card and the navbar usage menu need from the metrics backend:
/// whether it is configured, and queries over it.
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
    /// @param window the instants the query covers, and the step it is sampled at
    List<Series> range(String query, MetricWindow window);

    /// Runs an instant query at one instant and returns one entry per resulting series. A funnel
    /// card uses this for a count over the selected range: an `increase(...[span])` evaluated at
    /// the range's end is that count, where a range query would sample it at every step instead.
    ///
    /// @param query PromQL/MetricsQL expression
    /// @param at the instant the query is evaluated at
    List<Series> instant(String query, Instant at);

    /// One value at one instant.
    record Point(Instant timestamp, double value) {}

    /// One result series and the labels the backend returned for it.
    ///
    /// Queries aggregate with `sum by (...)`, so the grouping label is the series name the legend
    /// should show.
    record Series(Map<String, String> labels, List<Point> points) {

        /// Copies the labels and points so a caller cannot change the series through them.
        public Series {
            labels = Map.copyOf(labels);
            points = List.copyOf(points);
        }

        private static final List<String> NAME_LABELS = List.of(
                "table_fqn",
                "outcome",
                "result",
                "type",
                "op",
                "kind",
                "stage",
                "consumergroup",
                "application",
                "datname");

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
