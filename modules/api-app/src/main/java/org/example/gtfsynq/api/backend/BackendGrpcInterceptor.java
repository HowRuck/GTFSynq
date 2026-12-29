package org.example.gtfsynq.api.backend;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.quarkus.grpc.GlobalInterceptor;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/// Reads the {@code backend} gRPC metadata header into the request-scoped {@link BackendContext}.
///
/// ui-app attaches the header on every call (its client interceptor), so the console's backend
/// selector reaches this service without any proto change. A missing or unrecognised value
/// leaves the context untouched, and the configured default applies.
@GlobalInterceptor
@ApplicationScoped
public class BackendGrpcInterceptor implements ServerInterceptor {

    static final Metadata.Key<String> BACKEND_KEY = Metadata.Key.of("backend", Metadata.ASCII_STRING_MARSHALLER);

    private final BackendContext context;

    @Inject
    public BackendGrpcInterceptor(BackendContext context) {
        this.context = context;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        var backend = Backend.parse(headers.get(BACKEND_KEY), null);
        if (backend != null) {
            context.set(backend);
        }
        return next.startCall(call, headers);
    }
}
