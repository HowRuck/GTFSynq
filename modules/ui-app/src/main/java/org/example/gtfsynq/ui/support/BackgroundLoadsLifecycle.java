package org.example.gtfsynq.ui.support;

import io.quarkus.runtime.ShutdownEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

/// Stops the console's shared background executor when the application shuts down.
@ApplicationScoped
public class BackgroundLoadsLifecycle {

    void shutdown(@Observes ShutdownEvent event) {
        BackgroundLoads.shutdown();
    }
}
