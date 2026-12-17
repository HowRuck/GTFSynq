package org.example.gtfsynq.store.adapter.outbound.database;

/// The static tables one revision writes, declared in swap order. Single source for which
/// tables exist and what they are named: the upsert statements, the staging DDL, the partition
/// swap, the row counts and the per-table metric tags all derive from these constants, so
/// adding a table is one constant here plus its upsert SQL in {@link StaticFeedWriter}.
///
/// The declaration order is not load-bearing - the static tables carry no foreign keys, so
/// detach and attach are independent per table - but keeping it stable keeps the DDL sequence
/// identical across refactors.
enum StaticTable {
    STOP_TIMES("static_stop_times"),
    TRIPS("static_trips"),
    ROUTES("static_routes"),
    STOPS("static_stops"),
    CALENDAR_DATES("static_calendar_dates"),
    CALENDAR("static_calendar"),
    AGENCY("static_agency");

    private final String tableName;

    StaticTable(String tableName) {
        this.tableName = tableName;
    }

    /// The SQL table name, also the tag of the per-table metric series.
    String tableName() {
        return tableName;
    }
}
