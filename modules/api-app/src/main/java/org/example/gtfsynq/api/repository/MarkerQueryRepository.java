package org.example.gtfsynq.api.repository;

import static org.example.gtfsynq.api.repository.QuerySupport.*;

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

    /// jOOQ context over the pooled datasource; the query text itself stays plain SQL (see
    /// {@link #liveTripMarkers()}).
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
        // update.
        var sql = """
            SELECT h.feed_id::text AS feed_id, h.trip_update_id,
                   ls.stop_time, ls.stop_sequence,
                   latest.stop_lat, latest.stop_lon, latest.stop_name,
                   r.route_short_name, r.route_type, t.trip_short_name,
                   m.route_id, m.trip_id, m.entity_id,
                   ls.delay_seconds AS current_delay
            FROM rt_trip_latest_stop ls
            JOIN rt_trip_updates_hot h ON h.trip_update_id = ls.trip_update_id
            LEFT JOIN rt_trip_updates_meta m ON m.id = h.trip_update_id
            LEFT JOIN static_trips t ON t.feed_id = h.feed_id AND t.trip_id = m.trip_id
            LEFT JOIN static_routes r
                   ON r.feed_id = h.feed_id AND r.route_id = COALESCE(t.route_id, m.route_id)
            LEFT JOIN static_agency a
                   ON a.feed_id = h.feed_id AND a.agency_id = COALESCE(r.agency_id, '')
            LEFT JOIN static_stops latest
                   ON latest.feed_id = h.feed_id AND latest.stop_id = ls.stop_id
            -- The trip's final static stop, materialized by store-app as it writes the hot
            -- tables: the schedule's last stop sequence and its planned-time offset, so this
            -- refresh pays no per-row probe into static_stop_times. Used to tell a running trip
            -- from one that has already finished - the hot tables keep an ended trip for the
            -- retention window (one hour by default) after its last update, so the map has to
            -- stop drawing it from the schedule rather than wait for the row to be pruned. A trip
            -- whose row is missing (written before the materialization existed, or dropped by a
            -- static revision swap) simply keeps its marker until its next update rebuilds it.
            LEFT JOIN rt_trip_terminal_stop terminal ON terminal.trip_update_id = h.trip_update_id
            -- The materialized row carries a cursor while the trip has not reached its first stop
            -- yet (stop_sequence IS NULL); such a trip has no reached stop to plot until the
            -- store-app advancer rebuilds the row, so it is filtered out here.
            --
            -- A trip without a position has no marker; the live rows carry the stop id, so a
            -- feed whose static stops have no coordinates drops out here.
            WHERE ls.stop_sequence IS NOT NULL
              AND latest.stop_lat IS NOT NULL AND latest.stop_lon IS NOT NULL
              -- Once the reached stop is the final one and its predicted (or, when the feed
              -- publishes no prediction there, its planned) time has passed, the trip is over.
              -- The grace period keeps a trip visible while it is arriving, even though the
              -- terminal time has just gone by. The planned time is the materialized offset added
              -- to the service day and resolved in the agency timezone - the same expression the
              -- read-time lateral used to compute per row.
              AND NOT (
                  terminal.last_stop_sequence IS NOT NULL
                  AND ls.stop_sequence >= terminal.last_stop_sequence
                  AND COALESCE(ls.stop_time, ((m.start_date + terminal.last_stop_offset)
                      AT TIME ZONE COALESCE(a.agency_timezone, 'UTC'))) IS NOT NULL
                  AND COALESCE(ls.stop_time, ((m.start_date + terminal.last_stop_offset)
                      AT TIME ZONE COALESCE(a.agency_timezone, 'UTC')))
                      < now() - make_interval(secs => ?)
              )
            """;
        // The statement text stays plain SQL - the materialized reads and the make_interval
        // grace comparison have no DSL form - but execution and mapping run on the DSL context.
        try {
            var rows = dsl.resultQuery(sql, (double) endedGraceSeconds).fetch();
            // One marker per trip: a feed can publish several hot rows for the same trip (another
            // entity or service date), and the row whose reached stop is latest in time is the
            // current prediction.
            var byTrip = new HashMap<TripKey, MarkerRow>();
            List<TripMarkerDto> unkeyed = new ArrayList<>();
            for (var r : rows) {
                var marker = new TripMarkerDto(
                        r.get("trip_update_id", Long.class),
                        r.get("stop_lat", Double.class),
                        r.get("stop_lon", Double.class),
                        r.get("route_short_name", String.class),
                        r.get("trip_short_name", String.class),
                        r.get("route_id", String.class),
                        r.get("trip_id", String.class),
                        r.get("route_type", Integer.class),
                        r.get("stop_name", String.class),
                        r.get("current_delay", Integer.class),
                        utc(r, "stop_time"));
                var keyId = r.get("trip_id", String.class);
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
                var stopTime = utc(r, "stop_time");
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
