package org.example.gtfsynq.ui.diagnostics;

import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SessionLockMonitorTest {

    private final SessionLockMonitor monitor = new SessionLockMonitor();

    @AfterEach
    void clearHolds() {
        monitor.released();
    }

    @Test
    void aHeldLockIsReportedUntilItIsReleased() {
        monitor.requested();
        var hold = monitor.acquired();

        assertThat(hold.thread())
                .as("the acquiring thread identifies the holder")
                .isEqualTo(Thread.currentThread());
        assertThat(monitor.heldLongerThan(Duration.ZERO).size()).isEqualTo(1);

        assertThat(monitor.released()).isEqualTo(hold);
        assertThat(monitor.heldLongerThan(Duration.ZERO).isEmpty())
                .as("a released lock is no longer held")
                .isTrue();
    }

    @Test
    void theWaitIsMeasuredFromTheRequest() throws InterruptedException {
        monitor.requested();
        Thread.sleep(Duration.ofMillis(20));
        var hold = monitor.acquired();

        assertThat(hold.waited().toMillis() >= 15)
                .as("the wait must cover the time between the request and the acquisition, was " + hold.waited())
                .isTrue();
    }

    @Test
    void aHoldShorterThanTheThresholdIsNotReported() {
        monitor.acquired();

        assertThat(monitor.heldLongerThan(Duration.ofMinutes(1)).isEmpty())
                .as("a fresh hold is not stuck yet")
                .isTrue();
        assertThat(monitor.heldLongerThan(Duration.ZERO).size()).isEqualTo(1);
    }

    @Test
    void theAcquisitionStackNamesTheCodeThatTookTheLock() {
        monitor.acquired();

        var hold = monitor.heldLongerThan(Duration.ZERO).getFirst();

        assertThat(hold.formattedAcquisitionStack().contains("SessionLockMonitorTest"))
                .as("the stack must point at the caller, was:\n" + hold.formattedAcquisitionStack())
                .isTrue();
    }

    @Test
    void releasingWithoutAcquiringIsHarmless() {
        assertThat(monitor.released()).isNull();
        monitor.requested();
        assertThat(monitor.released())
                .as("a request that never acquired must not create a hold")
                .isNull();
        assertThat(monitor).isNotNull();
    }
}
