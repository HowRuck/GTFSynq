package org.example.gtfsynq.store.adapter.outbound.database;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.example.gtfsynq.store.adapter.outbound.clickhouse.ClickHouseBookkeepingMirror;

/// Registry of known feeds: one row per feed id carrying the country (ISO 3166-1 alpha-2 code)
/// configured on the ingest app's source. Upserted from poll and ingestion events, which both
/// carry the country; a blank country is ignored so an older event without the field never
/// clears a known one.
@ApplicationScoped
public class FeedRegistryRepository {

    private static final String UPSERT_SQL = """
        INSERT INTO feeds (feed_id, country)
        VALUES (?, ?)
        ON CONFLICT (feed_id) DO UPDATE
        SET country = EXCLUDED.country
        WHERE EXCLUDED.country IS NOT NULL AND EXCLUDED.country <> ''
        """;

    private final DataSource dataSource;
    private final ClickHouseBookkeepingMirror clickHouseMirror;

    /// Uses the dedicated small "feed-poll-state" pool, like the other event-driven bookkeeping,
    /// so a long-running static-feed transaction on the main pool cannot starve the upsert.
    public FeedRegistryRepository(
            @io.quarkus.agroal.DataSource("feed-poll-state") DataSource dataSource,
            ClickHouseBookkeepingMirror clickHouseMirror) {
        this.dataSource = dataSource;
        this.clickHouseMirror = clickHouseMirror;
    }

    /// Registers the feed's country. Blank feed ids or countries are a no-op: the event carried
    /// nothing usable.
    ///
    /// @param feedId feed source identifier
    /// @param country ISO 3166-1 alpha-2 code, may be blank
    public void upsertCountry(String feedId, String country) {
        if (feedId == null || feedId.isEmpty() || country == null || country.isBlank()) {
            return;
        }
        try (var connection = dataSource.getConnection();
                var statement = connection.prepareStatement(UPSERT_SQL)) {
            statement.setString(1, feedId);
            statement.setString(2, country);
            statement.executeUpdate();
            // A/B test: mirror the committed row into ClickHouse (best-effort, read-back).
            clickHouseMirror.mirrorFeedCountry(feedId);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to register country for feed " + feedId, e);
        }
    }
}
