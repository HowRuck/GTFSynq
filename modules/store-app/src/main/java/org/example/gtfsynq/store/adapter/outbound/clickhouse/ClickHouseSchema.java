package org.example.gtfsynq.store.adapter.outbound.clickhouse;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.store.service.metrics.ClickHouseWriteMetrics;

/// Applies the ClickHouse schema (classpath:clickhouse/schema.sql) at startup when the A/B
/// backend is enabled, then triggers the one-time backfill of everything PostgreSQL already
/// holds.
///
/// store-app stays the only schema owner: the statements are idempotent
/// ({@code IF NOT EXISTS}) and never alter an existing table, so a restart is safe. A failure
/// to apply the schema is logged and leaves the app running PostgreSQL-only; every writer is
/// best-effort anyway, so the A/B backend degrades instead of taking the store app down.
@ApplicationScoped
@Slf4j
public class ClickHouseSchema {

    private final DataSource clickHouse;
    private final ClickHouseStaticMirror staticMirror;
    private final ClickHouseBookkeepingMirror bookkeepingMirror;
    private final ClickHouseMergeMirror mergeMirror;
    private final ClickHouseWriteMetrics metrics;
    private final boolean enabled;

    @Inject
    public ClickHouseSchema(
            @io.quarkus.agroal.DataSource("click-house") DataSource clickHouse,
            ClickHouseStaticMirror staticMirror,
            ClickHouseBookkeepingMirror bookkeepingMirror,
            ClickHouseMergeMirror mergeMirror,
            ClickHouseWriteMetrics metrics,
            @ConfigProperty(name = "gtfsynq.clickhouse.enabled", defaultValue = "false") boolean enabled) {
        this.clickHouse = clickHouse;
        this.staticMirror = staticMirror;
        this.bookkeepingMirror = bookkeepingMirror;
        this.mergeMirror = mergeMirror;
        this.metrics = metrics;
        this.enabled = enabled;
    }

    void onStart(@Observes StartupEvent event) {
        if (!enabled) {
            return;
        }
        try {
            applySchema();
        } catch (SQLException | UncheckedIOException e) {
            metrics.recordFailure("schema");
            log.error("Could not apply the ClickHouse schema; the A/B backend stays unavailable", e);
            return;
        }
        // Backfill on a virtual thread: mirroring a large static feed can take minutes and must
        // not delay startup or block the scheduler's carrier threads.
        Thread.ofVirtual().name("clickhouse-backfill").start(() -> {
            staticMirror.backfillRealtime();
            staticMirror.backfill();
            bookkeepingMirror.backfill();
            mergeMirror.backfillIfStale();
        });
    }

    private void applySchema() throws SQLException {
        String sql;
        try (var stream = getClass().getResourceAsStream("/clickhouse/schema.sql")) {
            if (stream == null) {
                // Missing from the runtime image (native builds bundle no application
                // resources by default): fail as best-effort like every other ClickHouse
                // error instead of crash-looping the whole app on startup.
                throw new UncheckedIOException(
                        new FileNotFoundException("clickhouse/schema.sql missing from the runtime image"));
            }
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Strip comment lines from the whole file BEFORE splitting on ';': comments contain
        // semicolons, and splitting first would turn a comment fragment into a statement.
        var statementSql = stripComments(sql);
        var applied = 0;
        try (var connection = clickHouse.getConnection();
                var statement = connection.createStatement()) {
            for (var candidate : statementSql.split(";")) {
                var trimmed = candidate.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                statement.execute(trimmed);
                applied++;
            }
        }
        log.info("Applied {} ClickHouse schema statements", applied);
    }

    /// Drops {@code --} comment lines so a comment never becomes part of an executed statement.
    private static String stripComments(String statement) {
        return statement
                .lines()
                .filter(line -> !line.stripLeading().startsWith("--"))
                .collect(Collectors.joining("\n"));
    }
}
