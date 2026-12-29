package org.example.gtfsynq.ui.client;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/// Attaches the selected query backend as the {@code backend} gRPC metadata header on every
/// api-app call, where api-app's {@code BackendGrpcInterceptor} reads it into the request-scoped
/// backend context.
///
/// Registered on the stub injection points with
/// {@code @RegisterClientInterceptor(BackendClientInterceptor.class)}, so no call site changes.
/// The header value is resolved when the call starts: interactive calls read the Vaadin session,
/// background threads fall back to the configured default (see {@link BackendSelection}).
@ApplicationScoped
public class BackendClientInterceptor implements ClientInterceptor {

    static final Metadata.Key<String> BACKEND_KEY = Metadata.Key.of("backend", Metadata.ASCII_STRING_MARSHALLER);

    private final BackendSelection selection;

    @Inject
    public BackendClientInterceptor(BackendSelection selection) {
        this.selection = selection;
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
            MethodDescriptor<ReqT, RespT> method, CallOptions callOptions, Channel next) {
        return new ForwardingClientCall.SimpleForwardingClientCall<ReqT, RespT>(next.newCall(method, callOptions)) {
            @Override
            public void start(Listener<RespT> responseListener, Metadata headers) {
                headers.put(BACKEND_KEY, selection.current());
                super.start(responseListener, headers);
            }
        };
    }
}
