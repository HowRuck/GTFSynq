package org.example.gtfsynq.ui.component.grid;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ColumnsTest {

    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void countdownDueWithinTheLastMinuteIsNow() {
        assertThat(Columns.countdownPart(NOW.minusSeconds(30), NOW)).isEqualTo("countdown-now");
        assertThat(Columns.countdownPart(NOW.plusSeconds(30), NOW)).isEqualTo("countdown-now");
    }

    @Test
    void countdownWithinFiveMinutesIsSoon() {
        assertThat(Columns.countdownPart(NOW.plusSeconds(90), NOW)).isEqualTo("countdown-soon");
        assertThat(Columns.countdownPart(NOW.plusSeconds(5 * 60), NOW)).isEqualTo("countdown-soon");
    }

    @Test
    void countdownWithinAQuarterHourIsUpcoming() {
        assertThat(Columns.countdownPart(NOW.plusSeconds(6 * 60), NOW)).isEqualTo("countdown-upcoming");
        assertThat(Columns.countdownPart(NOW.plusSeconds(15 * 60), NOW)).isEqualTo("countdown-upcoming");
    }

    @Test
    void countdownBeyondAQuarterHourHasNoPart() {
        assertThat(Columns.countdownPart(NOW.plusSeconds(16 * 60), NOW)).isNull();
        assertThat(Columns.countdownPart(NOW.plusSeconds(2 * 60 * 60), NOW)).isNull();
    }
}
