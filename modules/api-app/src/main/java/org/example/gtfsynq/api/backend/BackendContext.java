package org.example.gtfsynq.api.backend;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jspecify.annotations.Nullable;

/// The backend of the current request, set by {@link BackendGrpcInterceptor} (gRPC metadata)
/// or {@link BackendRestFilter} (REST query parameter / header) before the query runs.
///
/// Request-scoped so two concurrent console sessions can use different backends. Callers
/// without a request context (the scheduled marker refresh) must not touch this bean; they go
/// through {@link BackendRouter#currentBackend()}, which falls back to the configured default.
@RequestScoped
public class BackendContext {

    private final Backend defaultBackend;

    private @Nullable Backend current;

    @Inject
    public BackendContext(
            @ConfigProperty(name = "gtfsynq.api.backend", defaultValue = "postgres") String defaultBackend) {
        this.defaultBackend = Backend.parse(defaultBackend, Backend.POSTGRES);
    }

    /// The backend to serve this request from: the explicitly selected one, else the default.
    public Backend get() {
        return current == null ? defaultBackend : current;
    }

    public void set(Backend backend) {
        this.current = backend;
    }
}
