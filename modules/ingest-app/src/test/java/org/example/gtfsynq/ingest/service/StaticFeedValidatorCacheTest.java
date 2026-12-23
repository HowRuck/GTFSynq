package org.example.gtfsynq.ingest.service;

import static org.assertj.core.api.Assertions.*;

import org.example.gtfsynq.ingest.adapter.inbound.http.StaticFeedValidators;
import org.junit.jupiter.api.Test;

class StaticFeedValidatorCacheTest {

    private final StaticFeedValidatorCache cache = new StaticFeedValidatorCache();

    @Test
    void returnsEmptyValidatorsForAnUnknownFeed() {
        assertThat(cache.get("gtfs-test", "https://example.com/gtfs.zip").isEmpty())
                .isTrue();
    }

    @Test
    void returnsValidatorsStoredForTheSameUrl() {
        cache.put("gtfs-test", "https://example.com/gtfs.zip", new StaticFeedValidators("\"v1\"", "date"));

        var validators = cache.get("gtfs-test", "https://example.com/gtfs.zip");

        assertThat(validators.etag()).isEqualTo("\"v1\"");
        assertThat(validators.lastModified()).isEqualTo("date");
    }

    @Test
    void ignoresValidatorsOfADifferentUrl() {
        cache.put("gtfs-test", "https://example.com/gtfs.zip", new StaticFeedValidators("\"v1\"", "date"));

        assertThat(cache.get("gtfs-test", "https://example.com/new-gtfs.zip").isEmpty())
                .isTrue();
    }

    @Test
    void forgetsValidatorsOnDemand() {
        cache.put("gtfs-test", "https://example.com/gtfs.zip", new StaticFeedValidators("\"v1\"", "date"));

        cache.forget("gtfs-test");

        assertThat(cache.get("gtfs-test", "https://example.com/gtfs.zip").isEmpty())
                .isTrue();
    }

    @Test
    void storingEmptyValidatorsForgetsTheEntry() {
        cache.put("gtfs-test", "https://example.com/gtfs.zip", new StaticFeedValidators("\"v1\"", "date"));

        cache.put("gtfs-test", "https://example.com/gtfs.zip", StaticFeedValidators.none());

        assertThat(cache.get("gtfs-test", "https://example.com/gtfs.zip").isEmpty())
                .isTrue();
    }
}
