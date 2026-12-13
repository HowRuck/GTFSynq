package org.example.gtfsynq.ui.data;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/// The absolute window a metrics query covers, and the resolution it is sampled at.
///
/// The two ends and the step travel together because the step is what makes a long window readable:
/// a fifteen-minute window can afford a point every fifteen seconds, while a month of them would
/// arrive as forty thousand points that the chart could not draw and the browser would pay for. The
/// step is derived from the span instead of being chosen at every call site, so two panels asking
/// for the same window always align on the same timestamps.
///
/// @param start the first instant the query covers
/// @param end the last instant the query covers
public record MetricWindow(Instant start, Instant end) {

    /// The resolutions a window is sampled at, finest first. VictoriaMetrics takes the step in whole
    /// seconds, so nothing below one second is offered.
    private static final List<Duration> STEPS = List.of(
            Duration.ofSeconds(15),
            Duration.ofSeconds(30),
            Duration.ofMinutes(1),
            Duration.ofMinutes(5),
            Duration.ofMinutes(15),
            Duration.ofMinutes(30),
            Duration.ofHours(1),
            Duration.ofHours(6),
            Duration.ofHours(12),
            Duration.ofDays(1));

    /// How many points one query may return. Chart.js auto-skips the labels of a dense axis, so this
    /// is about the payload and the browser, not about the tick count: it keeps a month at about a
    /// hundred points instead of tens of thousands.
    private static final long MAX_POINTS = 180;

    public MetricWindow {
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("A window ends after it starts: " + start + " -> " + end);
        }
    }

    /// The window of `span` that ends at `end`.
    public static MetricWindow last(Duration span, Instant end) {
        return new MetricWindow(end.minus(span), end);
    }

    /// How much time the window covers.
    public Duration span() {
        return Duration.between(start, end);
    }

    /// The finest step that keeps the window at or below [MAX_POINTS], and the coarsest one when even
    /// that is exceeded.
    public Duration step() {
        for (var step : STEPS) {
            if (span().dividedBy(step) <= MAX_POINTS) {
                return step;
            }
        }
        return STEPS.getLast();
    }
}
