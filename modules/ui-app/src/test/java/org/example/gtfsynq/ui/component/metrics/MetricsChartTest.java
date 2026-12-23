package org.example.gtfsynq.ui.component.metrics;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.ui.data.MetricSource.Point;
import org.example.gtfsynq.ui.data.MetricSource.Series;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class MetricsChartTest {

    private static final Instant FIRST = Instant.ofEpochSecond(1700000000);
    private static final Instant SECOND = Instant.ofEpochSecond(1700000060);

    @Test
    void alignsSeriesOnTheSharedTimeAxis() {
        var success = new Series(Map.of("outcome", "success"), List.of(new Point(FIRST, 1), new Point(SECOND, 3)));
        var failure = new Series(Map.of("outcome", "failure"), List.of(new Point(FIRST, 2)));

        var root = new ObjectMapper().readTree(MetricsChart.payload(List.of(success, failure)));
        var data = root.path("data");

        assertThat(root.path("type").asString()).isEqualTo("line");
        assertThat(data.path("labels").size()).isEqualTo(2);

        var successData = data.path("datasets").path(0).path("data");
        assertThat(data.path("datasets").path(0).path("label").asString()).isEqualTo("success");
        assertThat(successData.path(1).asDouble()).isEqualTo(3.0);

        var failureData = data.path("datasets").path(1).path("data");
        assertThat(failureData.path(0).asDouble()).isEqualTo(2.0);
        // A series that has no value at a timestamp leaves a gap instead of shifting left.
        assertThat(failureData.path(1).isNull()).isTrue();
    }

    @Test
    void aWindowLongerThanADayCarriesTheDateOnItsAxis() {
        var twoDays = new Series(
                Map.of("outcome", "ok"), List.of(new Point(FIRST, 1), new Point(FIRST.plus(Duration.ofDays(2)), 2)));

        var labels = axisLabels(List.of(twoDays));

        assertThat(labels.get(0).matches("\\d{2}\\.\\d{2}\\. \\d{2}:\\d{2}"))
                .as(labels.get(0))
                .isTrue();
    }

    @Test
    void anHourLongWindowCarriesOnlyTheTimeOfDay() {
        var hour = new Series(
                Map.of("outcome", "ok"), List.of(new Point(FIRST, 1), new Point(FIRST.plus(Duration.ofHours(1)), 2)));

        var labels = axisLabels(List.of(hour));

        assertThat(labels.get(0).matches("\\d{2}:\\d{2}")).as(labels.get(0)).isTrue();
    }

    private static List<String> axisLabels(List<Series> series) {
        var root = new ObjectMapper().readTree(MetricsChart.payload(series));
        var labels = new ArrayList<String>();
        root.path("data").path("labels").forEach(label -> labels.add(label.asString()));
        return labels;
    }

    @Test
    void keepsDuplicateAndEmptySeriesNamesReadable() {
        var series = new Series(Map.of(), List.of(new Point(FIRST, 5)));

        var root = new ObjectMapper().readTree(MetricsChart.payload(List.of(series)));

        assertThat(root.path("data").path("datasets").path(0).path("label").asString())
                .isEqualTo("value");
    }
}
