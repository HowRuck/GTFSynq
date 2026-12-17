package org.example.gtfsynq.store.adapter.outbound.database;

import java.util.LinkedHashMap;
import java.util.Map;

/// Per-table write bookkeeping for one revision load: row counts, batch chunk counts and
/// write times, plus the stop-times COPY row counter. Pure data holder with summary
/// accessors; {@link StaticFeedWriter} records into it while streaming and reads the
/// summaries for the commit log, the revision marker and the metrics.
final class StaticTableStats {

    private final Map<String, Long> rowsByTable = new LinkedHashMap<>();

    private final Map<String, Long> tableNanos = new LinkedHashMap<>();

    private final Map<String, Integer> tableChunks = new LinkedHashMap<>();

    private long stopTimeRowsCopied;

    void addRows(String table, long rows) {
        rowsByTable.merge(table, rows, Long::sum);
    }

    long rowsFor(String table) {
        return rowsByTable.getOrDefault(table, 0L);
    }

    void addChunk(String table) {
        tableChunks.merge(table, 1, Integer::sum);
    }

    int chunksFor(String table) {
        return tableChunks.getOrDefault(table, 0);
    }

    void addNanos(String table, long nanos) {
        tableNanos.merge(table, nanos, Long::sum);
    }

    long nanosFor(String table) {
        return tableNanos.getOrDefault(table, 0L);
    }

    void addCopiedRows(long rows) {
        stopTimeRowsCopied += rows;
    }

    long copiedRows() {
        return stopTimeRowsCopied;
    }

    /// Rows written in total across all tables.
    long rows() {
        return rowsByTable.values().stream().mapToLong(Long::longValue).sum();
    }

    /// Rows written per table; empty for an already loaded revision.
    Map<String, Long> rowsByTable() {
        return Map.copyOf(rowsByTable);
    }

    /// Per-table write times as "table=12ms" pairs, for the commit summary log.
    String perTableMillis() {
        var summary = new StringBuilder();
        tableNanos.forEach((table, nanos) -> {
            if (!summary.isEmpty()) {
                summary.append(", ");
            }
            summary.append(table).append('=').append(nanos / 1_000_000).append("ms");
        });
        return summary.toString();
    }
}
