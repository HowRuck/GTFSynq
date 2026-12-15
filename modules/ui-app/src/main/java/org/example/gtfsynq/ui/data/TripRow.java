package org.example.gtfsynq.ui.data;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/// One live trip as the console shows it: a table row, and the header of the detail pane that opens
/// from it.
///
/// A plain value instead of the generated protocol message, so the components that render a trip do
/// not depend on the schema and a test builds a row without a protobuf builder. Every field of a
/// feed is optional in practice: a trip may carry no id, no static names, no delay and no times, so
/// absence is `null` rather than a protobuf presence flag.
public record TripRow(
        long tripUpdateId,
        String feedId,
        @Nullable String tripId,
        @Nullable String tripShortName,
        @Nullable String routeId,
        @Nullable String routeShortName,
        @Nullable String routeLongName,
        @Nullable String agencyName,
        @Nullable Integer routeType,
        @Nullable String startDate,
        @Nullable String startTime,
        @Nullable Integer currentDelay,
        @Nullable Instant lastSeenAt,
        @Nullable Instant scheduledStartAt,
        @Nullable Instant lastStopAt) {

    public TripRow {
        feedId = feedId == null ? "" : feedId;
    }

    /// A row that carries only the identity, for a pane that opens before its row has arrived.
    public static TripRow stub(long tripUpdateId) {
        return new TripRow(
                tripUpdateId, "", null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /// The trip label: the static short name when the feed publishes one, so most feeds fall back to
    /// the id.
    public @Nullable String tripName() {
        return tripShortName == null || tripShortName.isBlank() ? tripId : tripShortName;
    }

    /// The route label: the static long name, then its short name, then the id. GTFS requires one of
    /// the two names, but a feed may publish only one, and a live trip whose static trip is unknown
    /// has neither.
    public @Nullable String routeName() {
        if (routeLongName != null && !routeLongName.isBlank()) {
            return routeLongName;
        }
        if (routeShortName != null && !routeShortName.isBlank()) {
            return routeShortName;
        }
        return routeId;
    }

    /// The same row carrying the delay of its most advanced stop.
    ///
    /// The page query returns the trip-level delay, which lags the stop predictions; the detail pane
    /// overlays the newest one so its header and the table agree.
    public TripRow withCurrentDelay(@Nullable Integer seconds) {
        return new TripRow(
                tripUpdateId,
                feedId,
                tripId,
                tripShortName,
                routeId,
                routeShortName,
                routeLongName,
                agencyName,
                routeType,
                startDate,
                startTime,
                seconds,
                lastSeenAt,
                scheduledStartAt,
                lastStopAt);
    }
}
