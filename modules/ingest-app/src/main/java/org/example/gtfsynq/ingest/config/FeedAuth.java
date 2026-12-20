package org.example.gtfsynq.ingest.config;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/// Authentication material for one feed endpoint, resolved from a source's configuration.
///
/// A provider that requires a key receives it either in a header (`auth-header-name`) or as a
/// query parameter (`auth-query-param-name`); Trafiklab, for example, expects `?key=...`. A header
/// can carry a scheme in front of the key (`auth-header-scheme`), so opentransportdata.swiss
/// receives `Authorization: Bearer <key>`. The key never becomes part of the configured URL, so it
/// stays out of logs and published feed metadata: only the request built here carries it.
///
/// The compact constructor normalizes blank values away and rejects inconsistent combinations,
/// so an instance is always either fully usable or empty.
///
/// @param headerName name of the header carrying the key, or empty
/// @param headerScheme scheme prefixing the key in the header (e.g. `Bearer`), or empty
/// @param queryParamName name of the query parameter carrying the key, or empty
/// @param apiKey the secret key, or empty when the feed is public
public record FeedAuth(
        Optional<String> headerName,
        Optional<String> headerScheme,
        Optional<String> queryParamName,
        Optional<String> apiKey) {

    private static final FeedAuth NONE = new FeedAuth(Optional.empty(), Optional.empty(), Optional.empty());

    /// Creates auth whose header carries the bare key, without a scheme.
    public FeedAuth(Optional<String> headerName, Optional<String> queryParamName, Optional<String> apiKey) {
        this(headerName, Optional.empty(), queryParamName, apiKey);
    }

    public FeedAuth {
        headerName = headerName.filter(name -> !name.isBlank());
        headerScheme = headerScheme.filter(scheme -> !scheme.isBlank());
        queryParamName = queryParamName.filter(name -> !name.isBlank());
        apiKey = apiKey.filter(key -> !key.isBlank());

        if (headerScheme.isPresent() && headerName.isEmpty()) {
            throw new IllegalArgumentException("auth-header-scheme is configured but auth-header-name is missing");
        }
        if (apiKey.isEmpty() && (headerName.isPresent() || queryParamName.isPresent())) {
            throw new IllegalArgumentException(
                    "an auth header or query parameter name is configured but api-key is missing");
        }
        if (headerName.isPresent() && queryParamName.isPresent()) {
            throw new IllegalArgumentException("configure either auth-header-name or auth-query-param-name, not both");
        }
        if (apiKey.isPresent() && headerName.isEmpty() && queryParamName.isEmpty()) {
            throw new IllegalArgumentException(
                    "api-key is configured but neither auth-header-name nor auth-query-param-name is");
        }
    }

    /// No authentication: the feed is public.
    public static FeedAuth none() {
        return NONE;
    }

    /// Whether this endpoint sends a key at all.
    public boolean isPresent() {
        return apiKey.isPresent();
    }

    /// The URI to request: the configured URI with the key appended as a query parameter when
    /// query-parameter auth is configured, otherwise the URI unchanged. The original URI is
    /// preserved byte for byte; only the added pair is percent-encoded.
    public URI resolveUri(URI uri) {
        if (queryParamName.isEmpty()) {
            return uri;
        }

        var addition = encode(queryParamName.get()) + "=" + encode(apiKey.orElseThrow());
        var base = uri.toASCIIString();
        var hash = base.indexOf('#');
        var fragment = hash < 0 ? "" : base.substring(hash);
        if (hash >= 0) {
            base = base.substring(0, hash);
        }
        var separator = base.contains("?") ? "&" : "?";

        return URI.create(base + separator + addition + fragment);
    }

    /// Adds the authentication header to a request builder when header auth is configured,
    /// prefixed with the scheme (e.g. `Bearer <key>`) when one is configured.
    public void applyHeader(HttpRequest.Builder builder) {
        headerName.ifPresent(name -> {
            var key = apiKey.orElseThrow();
            builder.header(name, headerScheme.map(scheme -> scheme + " " + key).orElse(key));
        });
    }

    private static String encode(String value) {
        // URLEncoder is form encoding (space becomes +); a query parameter wants %20.
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
