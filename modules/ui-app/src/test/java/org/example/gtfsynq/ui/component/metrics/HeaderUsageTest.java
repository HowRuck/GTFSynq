package org.example.gtfsynq.ui.component.metrics;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.example.gtfsynq.ui.data.MetricSource.Point;
import org.example.gtfsynq.ui.data.MetricSource.Series;
import org.junit.jupiter.api.Test;

class HeaderUsageTest {

    @Test
    void picksTheNewestPointOfEveryLabelledSeries() {
        var cpu = new Series(
                Map.of("metric", "app_cpu"),
                List.of(new Point(Instant.EPOCH, 10), new Point(Instant.EPOCH.plusSeconds(30), 12)));
        var memory = new Series(Map.of("metric", "app_memory"), List.of(new Point(Instant.EPOCH, 1024)));

        var values = HeaderUsage.latestValues(List.of(cpu, memory));

        assertThat(values.get("app_cpu")).isEqualTo(12);
        assertThat(values.get("app_memory")).isEqualTo(1024);
    }

    @Test
    void ignoresSeriesWithoutAMetricLabel() {
        var series = new Series(Map.of(), List.of(new Point(Instant.EPOCH, 1)));

        assertThat(HeaderUsage.latestValues(List.of(series)).isEmpty()).isTrue();
    }

    @Test
    void ignoresSeriesWithoutPoints() {
        var series = new Series(Map.of("metric", "app_cpu"), List.of());

        assertThat(HeaderUsage.latestValues(List.of(series)).isEmpty()).isTrue();
    }
}
