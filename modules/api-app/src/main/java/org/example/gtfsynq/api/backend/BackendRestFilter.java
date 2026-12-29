package org.example.gtfsynq.api.backend;

import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.ext.Provider;

/// Reads the {@code backend} REST query parameter (or {@code X-GTFSynq-Backend} header) into the
/// request-scoped {@link BackendContext}, so the REST resources can be A/B tested with a plain
/// URL parameter, for example {@code /api/rt/station-board?stopUid=...&backend=clickhouse}.
@Provider
public class BackendRestFilter implements ContainerRequestFilter {

    private final BackendContext context;

    @Inject
    public BackendRestFilter(BackendContext context) {
        this.context = context;
    }

    @Override
    public void filter(ContainerRequestContext requestContext) {
        var value = requestContext.getUriInfo().getQueryParameters().getFirst("backend");
        if (value == null) {
            value = requestContext.getHeaderString("X-GTFSynq-Backend");
        }
        var backend = Backend.parse(value, null);
        if (backend != null) {
            context.set(backend);
        }
    }
}
