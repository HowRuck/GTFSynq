package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.api.repository.QuerySupport.*;
import static org.example.gtfsynq.jooq.tables.RtTripLatestStop.RT_TRIP_LATEST_STOP;
import static org.example.gtfsynq.jooq.tables.RtTripTerminalStop.RT_TRIP_TERMINAL_STOP;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesHot.RT_TRIP_UPDATES_HOT;
import static org.example.gtfsynq.jooq.tables.RtTripUpdatesMeta.RT_TRIP_UPDATES_META;
import static org.example.gtfsynq.jooq.tables.StaticAgency.STATIC_AGENCY;
import static org.example.gtfsynq.jooq.tables.StaticRoutes.STATIC_ROUTES;
import static org.example.gtfsynq.jooq.tables.StaticStops.STATIC_STOPS;
import static org.example.gtfsynq.jooq.tables.StaticTrips.STATIC_TRIPS;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.example.gtfsynq.api.dto.TripMarkerDto;
import org.example.gtfsynq.api.observability.Timed;
import org.example.gtfsynq.jooq.tables.RtTripLatestStop;
import org.example.gtfsynq.jooq.tables.RtTripTerminalStop;
import org.example.gtfsynq.jooq.tables.RtTripUpdatesHot;
import org.example.gtfsynq.jooq.tables.RtTripUpdatesMeta;
import org.example.gtfsynq.jooq.tables.StaticAgency;
import org.example.gtfsynq.jooq.tables.StaticRoutes;
import org.example.gtfsynq.jooq.tables.StaticStops;
import org.example.gtfsynq.jooq.tables.StaticTrips;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;

/// The live map markers: one positioned marker per live trip, deduplicated across the hot rows
/// a trip publishes. Unpaged on purpose - the map shows the whole live set, while the table
/// pages. The ended-trip grace is configured here because only the marker query applies it.
@ApplicationScoped
@Timed
public class MarkerQueryRepository {

    private static final RtTripLatestStop LS = RT_TRIP_LATEST_STOP.as("ls");
    private static final RtTripUpdatesHot H = RT_TRIP_UPDATES_HOT.as("h");
    private static final RtTripUpdatesMeta M = RT_TRIP_UPDATES_META.as("m");
    private static final StaticTrips T = STATIC_TRIPS.as("t");
    private static final StaticRoutes R = STATIC_ROUTES.as("r");
    private static final StaticAgency A = STATIC_AGENCY.as("a");
    private static final StaticStops LATEST = STATIC_STOPS.as("latest");
    private static final RtTripTerminalStop TERMINAL = RT_TRIP_TERMINAL_STOP.as("terminal");

    /// The ended-trip filter: once the reached stop is the final one and its predicted (or, when
    /// the feed publishes no prediction there, its planned) time has passed the grace period, the
    /// trip is over. Plain SQL because {@code AT TIME ZONE} and {@code make_interval(secs => ?)}
    /// have no clean DSL form; the table aliases match the DSL join aliases above.
    private static final String NOT_ENDED_CONDITION = """
        NOT (
            terminal.last_stop_sequence IS NOT NULL
            AND ls.stop_sequence >= terminal.last_stop_sequence
            AND COALESCE(ls.stop_time, ((m.start_date + terminal.last_stop_offset)
                AT TIME ZONE COALESCE(a.agency_timezone, 'UTC'))) IS NOT NULL
            AND COALESCE(ls.stop_time, ((m.start_date + terminal.last_stop_offset)
                AT TIME ZONE COALESCE(a.agency_timezone, 'UTC')))
                < now() - make_interval(secs => ?)
        )
        """;

    /// jOOQ context over the pooled datasource.
    private final DSLContext dsl;

    /// How long a trip stays on the map after reaching its final stop.
    private final long endedGraceSeconds;

    @Inject
    public MarkerQueryRepository(
            DataSource dataSource,
            @ConfigProperty(name = "gtfsynq.api.markers.ended-grace", defaultValue = "5m") Duration endedGrace,
            @ConfigProperty(name = "gtfsynq.api.query-timeout", defaultValue = "30s") Duration queryTimeout) {
        this.dsl = DSL.using(dataSource, SQLDialect.POSTGRES, settings(queryTimeout));
        this.endedGraceSeconds = Math.max(0, endedGrace.toSeconds());
    }

    /// One marker per live trip that has static coordinates for the most advanced stop it has already
    /// reached.
    ///
    /// Unpaged on purpose: the map shows the whole live set, while the table pages. The projection
    /// leaves out the stop count and the agency join the table query adds, so plotting every trip
    /// stays cheap.
    ///
    /// Some operators publish predictions for the whole route, including stops the trip has not
    /// reached yet. The position therefore comes from the highest stop sequence whose predicted time
    /// is not in the future; a stop without any time information cannot be classified, so it is kept
    /// rather than hiding a delay-only feed.
    ///
    /// A trip that has reached its final static stop, with a predicted (or planned) time older
    /// than {@code gtfsynq.api.markers.ended-grace}, is left out. The hot tables keep an ended trip
    /// for the retention window after its last update, so without this the map would draw it long
    /// after it finished.
    ///
    /// The position and the delay come from one backward primary-key scan per trip. The delay
    /// lookup the table uses only runs as a fallback for trips whose reached stop reports no delay,
    /// which keeps the marker identical to the table's current delay while halving the scans on a
    /// typical feed. Duplicate hot rows for the same trip (different entities or service dates) are
    /// reduced to the one whose reached stop has the latest actual time, so a cluster counts trips,
    /// not updates.
    public List<TripMarkerDto> liveTripMarkers() {
        // Reads the per-trip latest reached stop and the trip's terminal stop, both materialized
        // by store-app as it writes the hot tables, instead of resolving either here with a
        // lateral subquery per hot trip. Those laterals were millions of correlated probes into
        // the partitioned static_stop_times per refresh and measured past this datasource's 15s
        // statement_timeout at production hot-table sizes - where a timed-out refresh is
        // swallowed and the map silently keeps its last good snapshot.
        //
        // The terminal comparison itself stays here: it compares the reached stop with the trip's
        // final static stop, which is a property of the static schedule rather than of the live
        // update. The terminal join carries the schedule's last stop sequence and its planned-time
        // offset, so this refresh pays no per-row probe into static_stop_times. A trip whose row
        // is missing (written before the materialization existed, or dropped by a static revision
        // swap) simply keeps its marker until its next update rebuilds it.
        //
        // The materialized row carries a cursor while the trip has not reached its first stop yet
        // (stop_sequence IS NULL); such a trip has no reached stop to plot until the store-app
        // advancer rebuilds the row, so it is filtered out. A trip without a position has no
        // marker; the live rows carry the stop id, so a feed whose static stops have no
        // coordinates drops out here.
        try {
            var rows = dsl.select(
                            H.FEED_ID.cast(String.class).as("feed_id"),
                            H.TRIP_UPDATE_ID,
                            LS.STOP_TIME.as("reached_at"),
                            LS.STOP_SEQUENCE,
                            LATEST.STOP_LAT.as("lat"),
                            LATEST.STOP_LON.as("lon"),
                            LATEST.STOP_NAME,
                            R.ROUTE_SHORT_NAME,
                            R.ROUTE_TYPE,
                            T.TRIP_SHORT_NAME,
                            M.ROUTE_ID,
                            M.TRIP_ID,
                            M.ENTITY_ID,
                            LS.DELAY_SECONDS)
                    .from(LS)
                    .join(H)
                    .on(H.TRIP_UPDATE_ID.eq(LS.TRIP_UPDATE_ID))
                    .leftJoin(M)
                    .on(M.ID.eq(H.TRIP_UPDATE_ID))
                    .leftJoin(T)
                    .on(T.FEED_ID.eq(H.FEED_ID).and(T.TRIP_ID.eq(M.TRIP_ID)))
                    .leftJoin(R)
                    .on(R.FEED_ID.eq(H.FEED_ID).and(R.ROUTE_ID.eq(DSL.coalesce(T.ROUTE_ID, M.ROUTE_ID))))
                    .leftJoin(A)
                    .on(A.FEED_ID.eq(H.FEED_ID).and(A.AGENCY_ID.eq(DSL.coalesce(R.AGENCY_ID, DSL.inline("")))))
                    .leftJoin(LATEST)
                    .on(LATEST.FEED_ID.eq(H.FEED_ID).and(LATEST.STOP_ID.eq(LS.STOP_ID)))
                    .leftJoin(TERMINAL)
                    .on(TERMINAL.TRIP_UPDATE_ID.eq(H.TRIP_UPDATE_ID))
                    .where(
                            LS.STOP_SEQUENCE.isNotNull(),
                            LATEST.STOP_LAT.isNotNull().and(LATEST.STOP_LON.isNotNull()),
                            DSL.condition(NOT_ENDED_CONDITION, (double) endedGraceSeconds))
                    .fetch();
            // One marker per trip: a feed can publish several hot rows for the same trip (another
            // entity or service date), and the row whose reached stop is latest in time is the
            // current prediction.
            var byTrip = new HashMap<TripKey, MarkerRow>();
            List<TripMarkerDto> unkeyed = new ArrayList<>();
            for (var r : rows) {
                // DTO fields map by name (snake_case columns match camelCase components);
                // only the dedup-only columns are read manually below.
                var marker = r.into(TripMarkerDto.class);
                var keyId = marker.tripId();
                if (keyId == null || keyId.isBlank()) {
                    // Some feeds publish frequency-based updates without a trip id; the entity id
                    // is then the only stable identifier across messages.
                    var entityId = r.get("entity_id", String.class);
                    keyId = entityId == null || entityId.isBlank() ? null : "entity:" + entityId;
                }
                if (keyId == null) {
                    // Without either identifier there is nothing to deduplicate on.
                    unkeyed.add(marker);
                    continue;
                }
                var stopTime = marker.reachedAt();
                var stopSequence = getInt(r, "stop_sequence");
                var key = new TripKey(r.get("feed_id", String.class), keyId);
                var existing = byTrip.get(key);
                if (existing == null || isLater(stopTime, stopSequence, existing.stopTime(), existing.stopSequence())) {
                    byTrip.put(key, new MarkerRow(marker, stopTime, stopSequence));
                }
            }
            var items = new ArrayList<TripMarkerDto>(byTrip.size() + unkeyed.size());
            byTrip.values().forEach(row -> items.add(row.marker()));
            items.addAll(unkeyed);
            return items;
        } catch (DataAccessException e) {
            throw new IllegalStateException("Failed to query GTFS data", e);
        }
    }

    /// Whether a marker's reached stop is later than the one kept so far for the same trip.
    static boolean isLater(
            OffsetDateTime candidateTime, int candidateSequence, OffsetDateTime existingTime, int existingSequence) {
        if (candidateTime != null && existingTime != null) {
            var comparison = candidateTime.compareTo(existingTime);
            if (comparison != 0) {
                return comparison > 0;
            }
        } else if (candidateTime != null) {
            return true;
        } else if (existingTime != null) {
            return false;
        }
        return candidateSequence > existingSequence;
    }

    /// Trip identity for marker deduplication; trip ids are only unique within a feed.
    private record TripKey(String feedId, String tripId) {}

    private record MarkerRow(TripMarkerDto marker, OffsetDateTime stopTime, int stopSequence) {}
}
