package org.example.gtfsynq.shared.observability;

import static org.assertj.core.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Locale;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Kind;
import org.example.gtfsynq.shared.observability.LiveUpdateMetrics.Stage;
import org.junit.jupiter.api.Test;

class LiveUpdateMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final LiveUpdateMetrics metrics = new LiveUpdateMetrics(registry);

    @Test
    void countsUpdatesByFeedKindAndStage() {
        metrics.record("hsl", Kind.TRIP_UPDATE, Stage.RAW, 1);
        metrics.record("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW, 3);
        metrics.record("hsl", Kind.TRIP_UPDATE, Stage.RAW, 2);

        assertThat(count("hsl", Kind.TRIP_UPDATE, Stage.RAW)).isEqualTo(3.0);
        assertThat(count("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW)).isEqualTo(3.0);
    }

    @Test
    void keepsFeedsKindsAndStagesApart() {
        metrics.record("hsl", Kind.TRIP_UPDATE, Stage.RAW, 1);
        metrics.record("trafiklab", Kind.TRIP_UPDATE, Stage.RAW, 2);
        metrics.record("hsl", Kind.TRIP_UPDATE, Stage.AFTER_STREAM, 4);
        metrics.record("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW, 8);

        assertThat(count("hsl", Kind.TRIP_UPDATE, Stage.RAW)).isEqualTo(1.0);
        assertThat(count("trafiklab", Kind.TRIP_UPDATE, Stage.RAW)).isEqualTo(2.0);
        assertThat(count("hsl", Kind.TRIP_UPDATE, Stage.AFTER_STREAM)).isEqualTo(4.0);
        assertThat(count("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW)).isEqualTo(8.0);
    }

    @Test
    void ignoresNonPositiveCounts() {
        metrics.record("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW, 0);

        assertThat(registry.getMeters().size())
                .as("a trip update without stop time updates registers no series")
                .isEqualTo(0);
    }

    private double count(String feedId, Kind kind, Stage stage) {
        return registry.get("gtfs.live.updates")
                .tag("feed", feedId)
                .tag("kind", kind.name().toLowerCase(Locale.ROOT))
                .tag("stage", stage.name().toLowerCase(Locale.ROOT))
                .counter()
                .count();
    }
}
