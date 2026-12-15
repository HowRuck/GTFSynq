package org.example.gtfsynq.shared.util;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/// Stops an owned {@link ExecutorService} with a bounded wait instead of closing it indefinitely.
public final class GracefulShutdown {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    private GracefulShutdown() {}

    /// Shuts down the executor, waits up to ten seconds for running tasks, then cancels the rest.
    ///
    /// @param executor the executor owned by the caller
    public static void shutdown(ExecutorService executor) {
        shutdown(executor, DEFAULT_TIMEOUT);
    }

    /// Shuts down the executor, waits up to {@code timeout} for running tasks, then cancels the rest.
    ///
    /// @param executor the executor owned by the caller
    /// @param timeout how long to wait for graceful completion before cancelling
    public static void shutdown(ExecutorService executor, Duration timeout) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
