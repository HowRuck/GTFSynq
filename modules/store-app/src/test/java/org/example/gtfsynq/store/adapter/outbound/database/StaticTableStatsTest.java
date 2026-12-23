package org.example.gtfsynq.store.adapter.outbound.database;

import static org.assertj.core.api.Assertions.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StaticTableStatsTest {

    @Test
    void emptyStatsSummarizeAsZero() {
        var stats = new StaticTableStats();

        assertThat(stats.rows()).isEqualTo(0);
        assertThat(stats.rowsFor("static_routes")).isEqualTo(0);
        assertThat(stats.chunksFor("static_routes")).isEqualTo(0);
        assertThat(stats.nanosFor("static_routes")).isEqualTo(0);
        assertThat(stats.copiedRows()).isEqualTo(0);
        assertThat(stats.rowsByTable().isEmpty()).isTrue();
        assertThat(stats.perTableMillis()).isEqualTo("");
    }

    @Test
    void accumulatesRowsChunksAndNanosPerTable() {
        var stats = new StaticTableStats();

        stats.addRows("static_routes", 3);
        stats.addRows("static_routes", 2);
        stats.addRows("static_stops", 7);
        stats.addChunk("static_routes");
        stats.addChunk("static_routes");
        stats.addNanos("static_routes", 2_000_000);
        stats.addNanos("static_routes", 500_000);

        assertThat(stats.rows()).isEqualTo(12);
        assertThat(stats.rowsFor("static_routes")).isEqualTo(5);
        assertThat(stats.rowsFor("static_stops")).isEqualTo(7);
        assertThat(stats.chunksFor("static_routes")).isEqualTo(2);
        assertThat(stats.chunksFor("static_stops")).isEqualTo(0);
        assertThat(stats.nanosFor("static_routes")).isEqualTo(2_500_000);
        assertThat(stats.rowsByTable()).isEqualTo(Map.of("static_routes", 5L, "static_stops", 7L));
    }

    @Test
    void countsCopiedStopTimeRowsSeparately() {
        var stats = new StaticTableStats();

        stats.addCopiedRows(100);
        stats.addCopiedRows(23);

        assertThat(stats.copiedRows()).isEqualTo(123);
        assertThat(stats.rows())
                .as("COPY rows are not double-counted in the batch row total")
                .isEqualTo(0);
    }

    @Test
    void formatsPerTableMillisAsCommaSeparatedPairs() {
        var stats = new StaticTableStats();

        stats.addNanos("static_agency", 2_500_000);
        stats.addNanos("static_stop_times", 12_999_999);

        assertThat(stats.perTableMillis()).isEqualTo("static_agency=2ms, static_stop_times=12ms");
    }
}
