package org.example.gtfsynq.ui.support;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.example.gtfsynq.shared.util.GracefulShutdown;

/// The thread pool a view hands its slow work to.
///
/// One pool for the console, on virtual threads: a page keeps a few multi-second gRPC calls in
/// flight, and the common fork-join pool would park its few carrier threads and stall every other
/// page that shares them. Virtual threads cost nothing while they wait, so a poll that overlaps a
/// slow query does not starve anything.
///
/// Work submitted here runs off the UI thread and off the session lock, so a task must not touch a
/// component: it returns to the UI with `UI.access` and the view decides there.
public final class BackgroundLoads {

    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private BackgroundLoads() {}

    /// The console's executor for backend calls made on a view's behalf.
    public static ExecutorService executor() {
        return EXECUTOR;
    }

    /// Stops the console's executor on application shutdown, waiting briefly for in-flight calls.
    static void shutdown() {
        GracefulShutdown.shutdown(EXECUTOR);
    }
}
