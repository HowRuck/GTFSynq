package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.jooq.tables.FeedPollState.FEED_POLL_STATE;
import static org.example.gtfsynq.jooq.tables.RtStopTimeUpdatesHot.RT_STOP_TIME_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesHot.RT_TRIP_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.StaticFeeds.STATIC_FEEDS;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.dto.FeedHealthDto;
import org.example.gtfsynq.api.dto.OverviewDto;
import org.example.gtfsynq.api.observability.Timed;
import org.example.gtfsynq.jooq.enums.FeedKind;
import org.example.gtfsynq.jooq.enums.FeedPollStatus;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record2;
import org.jooq.Result;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

/// The landing-page reads: the row counts of the overview and the feed id list, with the feed
/// health tiles derived from the last poll of each feed. Cached briefly, because the console
/// polls the overview on every navigation.
@ApplicationScoped
@Timed
public class OverviewQueryRepository {

    private static final long OVERVIEW_CACHE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private final DSLContext dsl;

    private volatile OverviewDto cachedOverview;

    private volatile long cachedOverviewAt;

    @Inject
    public OverviewQueryRepository(
            DataSource dataSource,
            @ConfigProperty(name = "gtfsynq.api.query-timeout", defaultValue = "30s") Duration queryTimeout) {
        this.dsl = DSL.using(dataSource, SQLDialect.POSTGRES, QuerySupport.settings(queryTimeout));
    }

    public OverviewDto overview() {
        var now = System.nanoTime();
        var cached = cachedOverview;
        if (cached != null && now - cachedOverviewAt < OVERVIEW_CACHE_NANOS) {
            return cached;
        }

        // Static counts are maintained on static_feeds by the store app, so only the two
        // current-state tables still need a scan here. Each count is a scalar-subquery field;
        // sum() of a bigint reads as numeric, hence the BigDecimal coalesce.
        try {
            var row = dsl.select(
                            DSL.field(dsl.selectCount().from(STATIC_FEEDS)),
                            DSL.field(dsl.select(DSL.coalesce(DSL.sum(STATIC_FEEDS.ROUTE_COUNT), BigDecimal.ZERO))
                                    .from(STATIC_FEEDS)),
                            DSL.field(dsl.select(DSL.coalesce(DSL.sum(STATIC_FEEDS.STOP_COUNT), BigDecimal.ZERO))
                                    .from(STATIC_FEEDS)),
                            DSL.field(dsl.select(DSL.coalesce(DSL.sum(STATIC_FEEDS.TRIP_COUNT), BigDecimal.ZERO))
                                    .from(STATIC_FEEDS)),
                            DSL.field(dsl.selectCount().from(RT_TRIP_UPDATES_HOT)),
                            DSL.field(dsl.selectCount().from(RT_STOP_TIME_UPDATES_HOT)),
                            DSL.field(dsl.select(DSL.max(RT_TRIP_UPDATES_HOT.LAST_SEEN_AT))
                                    .from(RT_TRIP_UPDATES_HOT)))
                    .fetchSingle();
            var lastSeenAt = row.get(6, OffsetDateTime.class);
            var result = new OverviewDto(
                    row.get(0, Long.class),
                    row.get(1, Long.class),
                    row.get(2, Long.class),
                    row.get(3, Long.class),
                    row.get(4, Long.class),
                    row.get(5, Long.class),
                    // The driver returned UTC; jOOQ reads the session zone - same instant.
                    lastSeenAt == null ? null : lastSeenAt.withOffsetSameInstant(ZoneOffset.UTC),
                    feedHealth("static"),
                    feedHealth("realtime"));
            cachedOverview = result;
            cachedOverviewAt = now;
            return result;
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to load overview", e);
        }
    }

    /// Counts the feeds of one kind by the state of their last poll. The rules match the health tiles
    /// on the overview: a failed poll is an error, a rate limit or a poll older than 15 minutes is a
    /// warning, and a feed that was never polled is unknown.
    private FeedHealthDto feedHealth(String kind) {
        try {
            var rows = switch (kind) {
                case "static" -> staticFeedHealth();
                case "realtime" -> realtimeFeedHealth();
                default -> throw new IllegalArgumentException("Unknown feed kind " + kind);
            };
            Map<String, Long> counts = new HashMap<>();
            for (var record : rows) {
                counts.put(record.get(0, String.class), record.get(1, Long.class));
            }
            return FeedHealthDto.of(counts);
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to load overview", e);
        }
    }

    /// The realtime feeds health: each feed's own poll rows, grouped by the health state.
    /// Groups by the output alias rather than the state expression: jOOQ would render the CASE
    /// twice with fresh bind values, which Postgres treats as two different expressions.
    private Result<Record2<String, Integer>> realtimeFeedHealth() {
        var state = feedState(FEED_POLL_STATE.LAST_STATUS, FEED_POLL_STATE.LAST_POLLED_AT);
        return dsl.select(state.as("state"), DSL.count())
                .from(FEED_POLL_STATE)
                .where(FEED_POLL_STATE.KIND.eq(FeedKind.realtime))
                .groupBy(DSL.field(DSL.name("state")))
                .fetch();
    }

    /// The static feeds health: the latest poll of each loaded feed. feed_poll_state holds one row
    /// per (kind, feed, source url), so the latest poll resolves through a lateral join ordered by
    /// recency; a feed that was never polled joins no row and its state reads 'unknown'.
    private Result<Record2<String, Integer>> staticFeedHealth() {
        var latestPoll = dsl.select(FEED_POLL_STATE.LAST_STATUS, FEED_POLL_STATE.LAST_POLLED_AT)
                .from(FEED_POLL_STATE)
                .where(FEED_POLL_STATE
                        .KIND
                        .eq(FeedKind.static_)
                        .and(FEED_POLL_STATE.FEED_ID.eq(STATIC_FEEDS.FEED_ID.cast(String.class))))
                .orderBy(FEED_POLL_STATE.LAST_POLLED_AT.desc())
                .limit(1);
        var latest = DSL.lateral(latestPoll).as("p");
        var state = feedState(
                DSL.field(DSL.name("p", "last_status"), FEED_POLL_STATE.LAST_STATUS.getDataType()),
                DSL.field(DSL.name("p", "last_polled_at"), FEED_POLL_STATE.LAST_POLLED_AT.getDataType()));
        return dsl.select(state.as("state"), DSL.count())
                .from(STATIC_FEEDS)
                .leftJoin(latest)
                .on(DSL.trueCondition())
                .groupBy(DSL.field(DSL.name("state")))
                .fetch();
    }

    /// Health state of a feed from its last poll. The status comparisons are typed enum bindings;
    /// only the staleness threshold keeps a SQL template, because jOOQ has no typed
    /// timestamptz-minus-interval form.
    private static Field<String> feedState(Field<FeedPollStatus> lastStatus, Field<OffsetDateTime> lastPolledAt) {
        var staleBefore = DSL.field("now() - interval '15 minutes'", OffsetDateTime.class);
        return DSL.when(lastStatus.isNull(), "unknown")
                .when(lastStatus.in(FeedPollStatus.HTTP_ERROR, FeedPollStatus.ERROR), "error")
                .when(lastStatus.eq(FeedPollStatus.RATE_LIMITED).or(lastPolledAt.lt(staleBefore)), "warning")
                .else_("healthy");
    }

    public List<String> feedIds() {
        // Probe the enum values instead of scanning the (potentially large) hot table.
        // Plain-SQL island: enum_range/unnest has no DSL form, so the statement text is kept
        // and only the execution moves onto the DSL context.
        var sql = """
            SELECT e::text
            FROM unnest(enum_range(NULL::feed_id_enum)) AS e
            WHERE EXISTS (SELECT 1 FROM static_feeds f WHERE f.feed_id = e)
               OR EXISTS (SELECT 1 FROM rt_trip_updates_hot h WHERE h.feed_id = e)
            ORDER BY 1
            """;
        try {
            return dsl.resultQuery(sql).fetch(record -> record.get(0, String.class));
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to list feeds", e);
        }
    }
}
