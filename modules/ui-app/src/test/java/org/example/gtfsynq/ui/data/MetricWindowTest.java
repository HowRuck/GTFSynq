package org.example.gtfsynq.ui.data;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/// The window's own rules: it ends after it starts, and its span decides how finely it is sampled.
class MetricWindowTest {

    private static final Instant END = Instant.parse("2026-12-13T12:00:00Z");

    @Test
    void aWindowThatEndsBeforeItStartsIsRefused() {
        assertThatThrownBy(() -> new MetricWindow(END, END)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MetricWindow(END, END.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lastCountsBackFromTheEnd() {
        var window = MetricWindow.last(Duration.ofHours(6), END);

        assertThat(window.start()).isEqualTo(END.minus(Duration.ofHours(6)));
        assertThat(window.span()).isEqualTo(Duration.ofHours(6));
    }

    @Test
    void aShortWindowIsSampledFinely() {
        assertThat(MetricWindow.last(Duration.ofMinutes(15), END).step()).isEqualTo(Duration.ofSeconds(15));
        assertThat(MetricWindow.last(Duration.ofHours(1), END).step()).isEqualTo(Duration.ofSeconds(30));
        assertThat(MetricWindow.last(Duration.ofHours(6), END).step()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aLongWindowIsSampledCoarselySoItsPayloadStaysSmall() {
        var week = MetricWindow.last(Duration.ofDays(7), END);
        var month = MetricWindow.last(Duration.ofDays(30), END);

        assertThat(week.step()).isEqualTo(Duration.ofHours(1));
        assertThat(month.step())
                .as("a month at a finer step would be thousands of points")
                .isEqualTo(Duration.ofHours(6));
        assertThat(month.span().dividedBy(month.step()))
                .as("the step keeps the window at about a hundred points")
                .isEqualTo(120);
    }
}
