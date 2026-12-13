package org.example.gtfsynq.ui.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/// The window's own rules: it ends after it starts, and its span decides how finely it is sampled.
class MetricWindowTest {

    private static final Instant END = Instant.parse("2026-12-13T12:00:00Z");

    @Test
    void aWindowThatEndsBeforeItStartsIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new MetricWindow(END, END));
        assertThrows(IllegalArgumentException.class, () -> new MetricWindow(END, END.minusSeconds(1)));
    }

    @Test
    void lastCountsBackFromTheEnd() {
        var window = MetricWindow.last(Duration.ofHours(6), END);

        assertEquals(END.minus(Duration.ofHours(6)), window.start());
        assertEquals(Duration.ofHours(6), window.span());
    }

    @Test
    void aShortWindowIsSampledFinely() {
        assertEquals(
                Duration.ofSeconds(15),
                MetricWindow.last(Duration.ofMinutes(15), END).step());
        assertEquals(
                Duration.ofSeconds(30),
                MetricWindow.last(Duration.ofHours(1), END).step());
        assertEquals(
                Duration.ofMinutes(5),
                MetricWindow.last(Duration.ofHours(6), END).step());
    }

    @Test
    void aLongWindowIsSampledCoarselySoItsPayloadStaysSmall() {
        var week = MetricWindow.last(Duration.ofDays(7), END);
        var month = MetricWindow.last(Duration.ofDays(30), END);

        assertEquals(Duration.ofHours(1), week.step());
        assertEquals(Duration.ofHours(6), month.step(), "a month at a finer step would be thousands of points");
        assertEquals(120, month.span().dividedBy(month.step()), "the step keeps the window at about a hundred points");
    }
}
