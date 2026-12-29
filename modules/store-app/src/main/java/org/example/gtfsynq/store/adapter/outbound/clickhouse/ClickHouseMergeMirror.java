package org.example.gtfsynq.store.adapter.outbound.clickhouse;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.store.service.metrics.ClickHouseWriteMetrics;

/// Mirrors the cross-feed stop-merge tables ({@code stop_clusters}, {@code static_stop_aliases},
/// {@code stop_merge_state}) into ClickHouse after a merge run.
///
/// Postgres replaces these tables in one transaction; the ClickHouse-native equivalent is a
/// staging table plus {@code EXCHANGE TABLES}, an atomic DDL swap, so readers never see a
/// half-written merge either. The copy reads the committed Postgres tables back via
/// {@link ClickHouseCopy}. {@code stop_merge_runs} is deliberately not mirrored: no api-app
/// query reads it.
@ApplicationScoped
@Slf4j
public class ClickHouseMergeMirror {

    private static final List<String> REPLACED_TABLES =
            List.of("stop_clusters", "static_stop_aliases", "stop_merge_state");

    private final ClickHouseCopy copy;
    private final DataSource clickHouse;
    private final ClickHouseWriteMetrics metrics;
    private final boolean enabled;

    @Inject
    public ClickHouseMergeMirror(
            ClickHouseCopy copy,
            @io.quarkus.agroal.DataSource("click-house") DataSource clickHouse,
            ClickHouseWriteMetrics metrics,
            @ConfigProperty(name = "gtfsynq.clickhouse.enabled", defaultValue = "false") boolean enabled) {
        this.copy = copy;
        this.clickHouse = clickHouse;
        this.metrics = metrics;
        this.enabled = enabled;
    }

    /// Mirrors the merge tables asynchronously after a successful merge run. Best-effort.
    public void afterMergeAsync() {
        if (!enabled) {
            return;
        }
        Thread.ofVirtual().name("clickhouse-merge-mirror").start(this::afterMerge);
    }

    private void afterMerge() {
        for (var table : REPLACED_TABLES) {
            var staging = "gtfsynq." + table + "_staging";
            var start = System.nanoTime();
            try (var connection = clickHouse.getConnection();
                    var statement = connection.createStatement()) {
                statement.execute("DROP TABLE IF EXISTS " + staging);
                statement.execute("CREATE TABLE " + staging + " AS gtfsynq." + table);
                var rows = copy.copyAll(table, staging);
                statement.execute("EXCHANGE TABLES gtfsynq." + table + " AND " + staging);
                statement.execute("DROP TABLE " + staging);
                metrics.recordWrite("merge", System.nanoTime() - start);
                metrics.recordRows(table, rows);
                log.info("Mirrored {} to ClickHouse ({} rows)", table, rows);
            } catch (SQLException e) {
                metrics.recordFailure("merge");
                log.warn("Could not mirror {} to ClickHouse", table, e);
            }
        }
    }
}
