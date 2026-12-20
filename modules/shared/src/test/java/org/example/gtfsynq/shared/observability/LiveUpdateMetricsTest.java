package org.example.gtfsynq.shared.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

        assertEquals(3.0, count("hsl", Kind.TRIP_UPDATE, Stage.RAW));
        assertEquals(3.0, count("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW));
    }

    @Test
    void keepsFeedsKindsAndStagesApart() {
        metrics.record("hsl", Kind.TRIP_UPDATE, Stage.RAW, 1);
        metrics.record("trafiklab", Kind.TRIP_UPDATE, Stage.RAW, 2);
        metrics.record("hsl", Kind.TRIP_UPDATE, Stage.AFTER_STREAM, 4);
        metrics.record("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW, 8);

        assertEquals(1.0, count("hsl", Kind.TRIP_UPDATE, Stage.RAW));
        assertEquals(2.0, count("trafiklab", Kind.TRIP_UPDATE, Stage.RAW));
        assertEquals(4.0, count("hsl", Kind.TRIP_UPDATE, Stage.AFTER_STREAM));
        assertEquals(8.0, count("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW));
    }

    @Test
    void ignoresNonPositiveCounts() {
        metrics.record("hsl", Kind.STOP_TIME_UPDATE, Stage.RAW, 0);

        assertEquals(0, registry.getMeters().size(), "a trip update without stop time updates registers no series");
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
