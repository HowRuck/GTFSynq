package org.example.gtfsynq.ui.data;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/// What a range means at the moment of a load: a rolling one follows the clock, an absolute one
/// stays where the user put it.
class MetricRangeTest {

    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    @Test
    void aRollingRangeEndsAtTheLoad() {
        var window = MetricRange.last(Duration.ofHours(6)).resolve(NOW);

        assertThat(window.end()).isEqualTo(NOW);
        assertThat(window.start()).isEqualTo(NOW.minus(Duration.ofHours(6)));
    }

    @Test
    void aRollingRangeMovesWithTheNextLoad() {
        var range = MetricRange.last(Duration.ofHours(1));

        var first = range.resolve(NOW);
        var later = range.resolve(NOW.plus(Duration.ofMinutes(30)));

        assertThat(later.end())
                .as("a refresh half an hour on asks for a newer hour")
                .isEqualTo(NOW.plus(Duration.ofMinutes(30)));
        assertThat(later.span()).as("the span it asks for does not change").isEqualTo(Duration.ofHours(1));
        assertThat(first.end()).isEqualTo(NOW);
    }

    @Test
    void theInstantsAUserPickedDoNotMove() {
        var start = Instant.parse("2026-12-01T08:00:00Z");
        var end = Instant.parse("2026-12-02T08:00:00Z");

        var window = new MetricRange.Between(start, end).resolve(NOW.plus(Duration.ofDays(3)));

        assertThat(window).isInstanceOf(MetricWindow.class);
        assertThat(window.start()).isEqualTo(start);
        assertThat(window.end())
                .as("an absolute range is the same window however late it is loaded")
                .isEqualTo(end);
    }
}
