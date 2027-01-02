package org.example.gtfsynq.ui.data;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/// One row of a station board: a live prediction, or the scheduled time filling a gap the feed
/// left, at one member stop of the selected cluster.
///
/// A plain value instead of the generated protocol message, so the board renders without the
/// schema and a test builds a row without a protobuf builder. A feed may omit the trip, route,
/// stop name, scheduled time, delay and destination, so absence is `null` rather than a presence
/// flag.
public record StationBoardRow(
        long tripUpdateId,
        String feedId,
        @Nullable String tripId,
        @Nullable String routeId,
        @Nullable String routeShortName,
        String stopId,
        @Nullable String stopName,
        int stopSequence,
        Instant eventTime,
        @Nullable Instant scheduledTime,
        @Nullable Integer delaySeconds,
        boolean delayBackfilled,
        String scheduleRelationship,
        @Nullable String destination,
        @Nullable String agencyName) {

    /// The line label: the static short name when the feed publishes one, otherwise the route id.
    public String line() {
        if (routeShortName != null && !routeShortName.isBlank()) {
            return routeShortName;
        }
        return routeId == null ? "" : routeId;
    }
}
