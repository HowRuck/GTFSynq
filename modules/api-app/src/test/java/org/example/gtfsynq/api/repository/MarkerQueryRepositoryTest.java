package org.example.gtfsynq.api.repository;

import static org.assertj.core.api.Assertions.*;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class MarkerQueryRepositoryTest {

    private static final OffsetDateTime EARLIER = OffsetDateTime.parse("2026-10-26T10:00:00Z");
    private static final OffsetDateTime LATER = OffsetDateTime.parse("2026-10-26T10:05:00Z");

    @Test
    void prefersTheLaterActualStopTime() {
        assertThat(MarkerQueryRepository.isLater(LATER, 3, EARLIER, 9))
                .as("the actual time wins over the sequence")
                .isTrue();
        assertThat(MarkerQueryRepository.isLater(EARLIER, 9, LATER, 3)).isFalse();
    }

    @Test
    void fallsBackToTheStopSequenceForEqualTimes() {
        assertThat(MarkerQueryRepository.isLater(EARLIER, 9, EARLIER, 3)).isTrue();
        assertThat(MarkerQueryRepository.isLater(EARLIER, 3, EARLIER, 9)).isFalse();
    }

    @Test
    void prefersAKnownTimeOverAnUnknownOne() {
        assertThat(MarkerQueryRepository.isLater(LATER, 3, null, 9)).isTrue();
        assertThat(MarkerQueryRepository.isLater(null, 9, LATER, 3)).isFalse();
    }

    @Test
    void fallsBackToTheStopSequenceWhenBothTimesAreUnknown() {
        assertThat(MarkerQueryRepository.isLater(null, 9, null, 3)).isTrue();
        assertThat(MarkerQueryRepository.isLater(null, 3, null, 9)).isFalse();
    }
}
