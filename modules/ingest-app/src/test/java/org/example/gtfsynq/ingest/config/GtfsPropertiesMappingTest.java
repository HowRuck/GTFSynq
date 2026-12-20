package org.example.gtfsynq.ingest.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.smallrye.config.SmallRyeConfigBuilder;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GtfsPropertiesMappingTest {

    @Test
    void mapsAStaticOnlySource() {
        var properties = map("gtfs.sources.static-only.static-config.url", "https://example.com/gtfs.zip");

        var source = properties.sources().get("static-only");

        assertNotNull(source);
        assertEquals("https://example.com/gtfs.zip", source.staticConfig().url().orElseThrow());
        assertTrue(source.realtimeConfig().urls().isEmpty());
    }

    @Test
    void mapsARealtimeOnlySource() {
        var properties = map(
                "gtfs.sources.realtime-only.realtime-config.urls",
                "https://example.com/trip-updates,https://example.com/vehicle-positions");

        var source = properties.sources().get("realtime-only");

        assertNotNull(source);
        assertTrue(source.staticConfig().url().isEmpty());
        assertEquals(
                List.of("https://example.com/trip-updates", "https://example.com/vehicle-positions"),
                source.realtimeConfig().urls().orElseThrow());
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

        assertTrue(auth.isPresent());
        assertEquals(Optional.of("key"), auth.queryParamName());
        assertEquals(Optional.of("secret"), auth.apiKey());
        assertTrue(realtime.requiresAuth());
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

        assertTrue(auth.isPresent());
        assertEquals(Optional.of("X-Api-Key"), auth.headerName());
        assertEquals(Optional.of("secret"), auth.apiKey());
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

        assertTrue(auth.isPresent());
        assertEquals(Optional.of("Authorization"), auth.headerName());
        assertEquals(Optional.of("Bearer"), auth.headerScheme());
        assertEquals(Optional.of("secret"), auth.apiKey());
    }

    @Test
    void rejectsAnIncompleteAuthConfiguration() {
        var properties = map(
                "gtfs.sources.broken.realtime-config.urls",
                "https://example.com/trip-updates",
                "gtfs.sources.broken.realtime-config.api-key",
                "secret");

        var realtime = properties.sources().get("broken").realtimeConfig();

        assertThrows(IllegalArgumentException.class, realtime::feedAuth);
    }

    private static GtfsProperties map(String... keyValues) {
        var builder = new SmallRyeConfigBuilder().withMapping(GtfsProperties.class);
        for (var i = 0; i < keyValues.length; i += 2) {
            builder.withDefaultValue(keyValues[i], keyValues[i + 1]);
        }

        return builder.build().getConfigMapping(GtfsProperties.class);
    }
}
