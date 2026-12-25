package org.example.gtfsynq.ingest.config;

import static org.assertj.core.api.Assertions.*;

import io.smallrye.config.SmallRyeConfigBuilder;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GtfsPropertiesMappingTest {

    @Test
    void mapsAStaticOnlySource() {
        var properties = map("gtfs.sources.static-only.static-config.url", "https://example.com/gtfs.zip");

        var source = properties.sources().get("static-only");

        assertThat(source).isNotNull();
        assertThat(source.staticConfig().url().orElseThrow()).isEqualTo("https://example.com/gtfs.zip");
        assertThat(source.realtimeConfig().urls().isEmpty()).isTrue();
    }

    @Test
    void mapsTheCountryOfASource() {
        var properties = map(
                "gtfs.sources.gtfs-de.country",
                "DE",
                "gtfs.sources.gtfs-de.static-config.url",
                "https://example.com/gtfs.zip");

        var source = properties.sources().get("gtfs-de");

        assertThat(source.country()).contains("DE");
    }

    @Test
    void countryIsEmptyWhenNotConfigured() {
        var properties = map("gtfs.sources.static-only.static-config.url", "https://example.com/gtfs.zip");

        assertThat(properties.sources().get("static-only").country()).isEmpty();
    }

    @Test
    void mapsARealtimeOnlySource() {
        var properties = map(
                "gtfs.sources.realtime-only.realtime-config.urls",
                "https://example.com/trip-updates,https://example.com/vehicle-positions");

        var source = properties.sources().get("realtime-only");

        assertThat(source).isNotNull();
        assertThat(source.staticConfig().url().isEmpty()).isTrue();
        assertThat(source.realtimeConfig().urls().orElseThrow())
                .isEqualTo(List.of("https://example.com/trip-updates", "https://example.com/vehicle-positions"));
    }

    @Test
    void mapsRealtimeQueryParameterAuth() {
        var properties = map(
                "gtfs.sources.trafiklab.realtime-config.urls",
                "https://example.com/trip-updates",
                "gtfs.sources.trafiklab.realtime-config.auth-query-param-name",
                "key",
                "gtfs.sources.trafiklab.realtime-config.api-key",
                "secret");

        var realtime = properties.sources().get("trafiklab").realtimeConfig();
        var auth = realtime.feedAuth();

        assertThat(auth.isPresent()).isTrue();
        assertThat(auth.queryParamName()).isEqualTo(Optional.of("key"));
        assertThat(auth.apiKey()).isEqualTo(Optional.of("secret"));
        assertThat(realtime.requiresAuth()).isTrue();
    }

    @Test
    void mapsStaticHeaderAuth() {
        var properties = map(
                "gtfs.sources.trafiklab.static-config.url",
                "https://example.com/gtfs.zip",
                "gtfs.sources.trafiklab.static-config.auth-header-name",
                "X-Api-Key",
                "gtfs.sources.trafiklab.static-config.api-key",
                "secret");

        var auth = properties.sources().get("trafiklab").staticConfig().feedAuth();

        assertThat(auth.isPresent()).isTrue();
        assertThat(auth.headerName()).isEqualTo(Optional.of("X-Api-Key"));
        assertThat(auth.apiKey()).isEqualTo(Optional.of("secret"));
    }

    @Test
    void mapsRealtimeHeaderAuthWithScheme() {
        var properties = map(
                "gtfs.sources.opentransportdata.realtime-config.urls",
                "https://example.com/trip-updates",
                "gtfs.sources.opentransportdata.realtime-config.auth-header-name",
                "Authorization",
                "gtfs.sources.opentransportdata.realtime-config.auth-header-scheme",
                "Bearer",
                "gtfs.sources.opentransportdata.realtime-config.api-key",
                "secret");

        var auth =
                properties.sources().get("opentransportdata").realtimeConfig().feedAuth();

        assertThat(auth.isPresent()).isTrue();
        assertThat(auth.headerName()).isEqualTo(Optional.of("Authorization"));
        assertThat(auth.headerScheme()).isEqualTo(Optional.of("Bearer"));
        assertThat(auth.apiKey()).isEqualTo(Optional.of("secret"));
    }

    @Test
    void rejectsAnIncompleteAuthConfiguration() {
        var properties = map(
                "gtfs.sources.broken.realtime-config.urls",
                "https://example.com/trip-updates",
                "gtfs.sources.broken.realtime-config.api-key",
                "secret");

        var realtime = properties.sources().get("broken").realtimeConfig();

        assertThatThrownBy(realtime::feedAuth).isInstanceOf(IllegalArgumentException.class);
    }

    private static GtfsProperties map(String... keyValues) {
        var builder = new SmallRyeConfigBuilder().withMapping(GtfsProperties.class);
        for (var i = 0; i < keyValues.length; i += 2) {
            builder.withDefaultValue(keyValues[i], keyValues[i + 1]);
        }

        return builder.build().getConfigMapping(GtfsProperties.class);
    }
}
