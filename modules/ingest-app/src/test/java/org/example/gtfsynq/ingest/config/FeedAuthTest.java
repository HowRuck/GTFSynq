package org.example.gtfsynq.ingest.config;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FeedAuthTest {

    @Test
    void noneIsEmptyAndLeavesTheUriUntouched() {
        var auth = FeedAuth.none();
        var uri = URI.create("https://example.com/feed");

        assertThat(auth.isPresent()).isFalse();
        assertThat(auth.resolveUri(uri)).isEqualTo(uri);
    }

    @Test
    void rejectsInconsistentParts() {
        // A name without a key.
        assertThatThrownBy(() ->
                        new FeedAuth(Optional.of("X-Api-Key"), Optional.empty(), Optional.empty(), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        // A key without a name.
        assertThatThrownBy(
                        () -> new FeedAuth(Optional.empty(), Optional.empty(), Optional.empty(), Optional.of("secret")))
                .isInstanceOf(IllegalArgumentException.class);
        // Both names at once.
        assertThatThrownBy(() -> new FeedAuth(
                        Optional.of("X-Api-Key"), Optional.empty(), Optional.of("key"), Optional.of("secret")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankPartsCountAsAbsent() {
        assertThat(new FeedAuth(Optional.of(" "), Optional.empty(), Optional.empty(), Optional.empty()).isPresent())
                .isFalse();
    }

    @Test
    void appendsTheKeyAsQueryParameter() {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("secret"));

        assertThat(auth.resolveUri(URI.create("https://example.com/feed")))
                .isEqualTo(URI.create("https://example.com/feed?key=secret"));
    }

    @Test
    void appendsToAnExistingQueryAndKeepsTheFragment() {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("secret"));

        assertThat(auth.resolveUri(URI.create("https://example.com/feed?a=1#frag")))
                .isEqualTo(URI.create("https://example.com/feed?a=1&key=secret#frag"));
    }

    @Test
    void percentEncodesTheKey() {
        var auth = new FeedAuth(Optional.empty(), Optional.empty(), Optional.of("key"), Optional.of("s e+c&ret"));

        assertThat(auth.resolveUri(URI.create("https://example.com/feed")))
                .isEqualTo(URI.create("https://example.com/feed?key=s%20e%2Bc%26ret"));
    }

    @Test
    void addsTheHeaderAndLeavesTheUriUntouchedWhenHeaderAuthIsConfigured() {
        var auth = new FeedAuth(Optional.of("X-Api-Key"), Optional.empty(), Optional.empty(), Optional.of("secret"));
        var uri = URI.create("https://example.com/feed");
        var builder = HttpRequest.newBuilder(uri);

        auth.applyHeader(builder);

        assertThat(builder.build().headers().firstValue("X-Api-Key")).isEqualTo(Optional.of("secret"));
        assertThat(auth.resolveUri(uri)).isEqualTo(uri);
    }

    @Test
    void addsNoHeaderWithoutHeaderAuth() {
        var builder = HttpRequest.newBuilder(URI.create("https://example.com/feed"));

        FeedAuth.none().applyHeader(builder);

        assertThat(builder.build().headers().map().isEmpty()).isTrue();
    }

    @Test
    void prefixesTheHeaderValueWithTheScheme() {
        var auth = new FeedAuth(
                Optional.of("Authorization"), Optional.of("Bearer"), Optional.empty(), Optional.of("secret"));
        var builder = HttpRequest.newBuilder(URI.create("https://example.com/feed"));

        auth.applyHeader(builder);

        assertThat(builder.build().headers().firstValue("Authorization")).isEqualTo(Optional.of("Bearer secret"));
    }

    @Test
    void rejectsASchemeWithoutAHeaderName() {
        assertThatThrownBy(() ->
                        new FeedAuth(Optional.empty(), Optional.of("Bearer"), Optional.empty(), Optional.of("secret")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankSchemeCountsAsAbsent() {
        var auth = new FeedAuth(Optional.of("X-Api-Key"), Optional.of(" "), Optional.empty(), Optional.of("secret"));
        var builder = HttpRequest.newBuilder(URI.create("https://example.com/feed"));

        auth.applyHeader(builder);

        assertThat(builder.build().headers().firstValue("X-Api-Key")).isEqualTo(Optional.of("secret"));
    }
}
