package org.example.gtfsynq.ingest.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FeedAuthTest {

    @Test
    void noneIsEmptyAndLeavesTheUriUntouched() {
        var auth = FeedAuth.none();
        var uri = URI.create("https://example.com/feed");

        assertFalse(auth.isPresent());
        assertEquals(uri, auth.resolveUri(uri));
    }

    @Test
    void rejectsInconsistentParts() {
        // A name without a key.
        assertThrows(
                IllegalArgumentException.class,
                () -> new FeedAuth(Optional.of("X-Api-Key"), Optional.empty(), Optional.empty(), Optional.empty()));
        // A key without a name.
        assertThrows(
                IllegalArgumentException.class,
                () -> new FeedAuth(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of("secret")));
        // Both names at once.
        assertThrows(
                IllegalArgumentException.class,
                () -> new FeedAuth(
                        Optional.of("X-Api-Key"), Optional.empty(), Optional.of("key"), Optional.of("secret")));
    }

    @Test
    void blankPartsCountAsAbsent() {
        assertFalse(new FeedAuth(Optional.of(" "), Optional.empty(), Optional.empty(), Optional.empty()).isPresent());
    }

    @Test
    void appendsTheKeyAsQueryParameter() {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("secret"));

        assertEquals(
                URI.create("https://example.com/feed?key=secret"),
                auth.resolveUri(URI.create("https://example.com/feed")));
    }

    @Test
    void appendsToAnExistingQueryAndKeepsTheFragment() {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("secret"));

        assertEquals(
                URI.create("https://example.com/feed?a=1&key=secret#frag"),
                auth.resolveUri(URI.create("https://example.com/feed?a=1#frag")));
    }

    @Test
    void percentEncodesTheKey() {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("s e+c&ret"));

        assertEquals(
                URI.create("https://example.com/feed?key=s%20e%2Bc%26ret"),
                auth.resolveUri(URI.create("https://example.com/feed")));
    }

    @Test
    void addsTheHeaderAndLeavesTheUriUntouchedWhenHeaderAuthIsConfigured() {
        var auth = new FeedAuth(Optional.of("X-Api-Key"), Optional.empty(), Optional.empty(), Optional.of("secret"));
        var uri = URI.create("https://example.com/feed");
        var builder = HttpRequest.newBuilder(uri);

        auth.applyHeader(builder);

        assertEquals(Optional.of("secret"), builder.build().headers().firstValue("X-Api-Key"));
        assertEquals(uri, auth.resolveUri(uri));
    }

    @Test
    void addsNoHeaderWithoutHeaderAuth() {
        var builder = HttpRequest.newBuilder(URI.create("https://example.com/feed"));

        FeedAuth.none().applyHeader(builder);

        assertTrue(builder.build().headers().map().isEmpty());
    }

    @Test
    void prefixesTheHeaderValueWithTheScheme() {
        var auth = new FeedAuth(
                Optional.of("Authorization"), Optional.of("Bearer"), Optional.empty(), Optional.of("secret"));
        var builder = HttpRequest.newBuilder(URI.create("https://example.com/feed"));

        auth.applyHeader(builder);

        assertEquals(Optional.of("Bearer secret"), builder.build().headers().firstValue("Authorization"));
    }

    @Test
    void rejectsASchemeWithoutAHeaderName() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FeedAuth(Optional.empty(), Optional.of("Bearer"), Optional.empty(), Optional.of("secret")));
    }

    @Test
    void blankSchemeCountsAsAbsent() {
        var auth = new FeedAuth(Optional.of("X-Api-Key"), Optional.of(" "), Optional.empty(), Optional.of("secret"));
        var builder = HttpRequest.newBuilder(URI.create("https://example.com/feed"));

        auth.applyHeader(builder);

        assertEquals(Optional.of("secret"), builder.build().headers().firstValue("X-Api-Key"));
    }
}
