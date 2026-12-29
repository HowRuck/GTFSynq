package org.example.gtfsynq.api.backend;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/// The query backend a request is served from.
///
/// Selected per request: the console passes {@code backend} as gRPC metadata (attached by
/// ui-app) or as a REST query parameter / {@code X-GTFSynq-Backend} header. Anything missing or
/// unrecognised falls back to the configured default ({@code gtfsynq.api.backend}).
public enum Backend {
    POSTGRES,
    CLICKHOUSE;

    /// Parses a header/parameter value; blank or unrecognised values yield {@code fallback}.
    public static @Nullable Backend parse(@Nullable String value, @Nullable Backend fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
