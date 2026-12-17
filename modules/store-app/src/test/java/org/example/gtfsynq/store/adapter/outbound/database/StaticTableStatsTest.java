package org.example.gtfsynq.store.adapter.outbound.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StaticTableStatsTest {

    @Test
    void emptyStatsSummarizeAsZero() {
        var stats = new StaticTableStats();

        assertEquals(0, stats.rows());
        assertEquals(0, stats.rowsFor("static_routes"));
        assertEquals(0, stats.chunksFor("static_routes"));
        assertEquals(0, stats.nanosFor("static_routes"));
        assertEquals(0, stats.copiedRows());
        assertTrue(stats.rowsByTable().isEmpty());
        assertEquals("", stats.perTableMillis());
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

        assertEquals(12, stats.rows());
        assertEquals(5, stats.rowsFor("static_routes"));
        assertEquals(7, stats.rowsFor("static_stops"));
        assertEquals(2, stats.chunksFor("static_routes"));
        assertEquals(0, stats.chunksFor("static_stops"));
        assertEquals(2_500_000, stats.nanosFor("static_routes"));
        assertEquals(Map.of("static_routes", 5L, "static_stops", 7L), stats.rowsByTable());
    }

    @Test
    void countsCopiedStopTimeRowsSeparately() {
        var stats = new StaticTableStats();

        stats.addCopiedRows(100);
        stats.addCopiedRows(23);

        assertEquals(123, stats.copiedRows());
        assertEquals(0, stats.rows(), "COPY rows are not double-counted in the batch row total");
    }

    @Test
    void formatsPerTableMillisAsCommaSeparatedPairs() {
        var stats = new StaticTableStats();

        stats.addNanos("static_agency", 2_500_000);
        stats.addNanos("static_stop_times", 12_999_999);

        assertEquals("static_agency=2ms, static_stop_times=12ms", stats.perTableMillis());
    }
}
