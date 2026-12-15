package org.example.gtfsynq.ui.client;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.TripMarker;
import org.example.gtfsynq.shared.protocol.query.TripMarkersReply;
import org.example.gtfsynq.ui.data.MarkerSnapshot;
import org.example.gtfsynq.ui.data.TripPosition;
import org.jspecify.annotations.Nullable;

/// Translates the marker reply into the console's own snapshot.
///
/// The one place that reads a live marker's presence flags and its epoch timestamp, so the map and
/// the rules over it never see a protobuf type: an unset label, route type, delay or instant must
/// stay absent rather than arrive as an empty string, a zero (a tram) or 1970.
final class MarkerSnapshots {

    private MarkerSnapshots() {}

    /// Maps one reply, dating it with the API's computation time.
    ///
    /// @param reply the marker reply
    /// @param requestedAt the client's clock when the reply arrived, used when the reply does not say
    ///     when it was computed, so a snapshot without a timestamp is not instantly stale
    static MarkerSnapshot of(TripMarkersReply reply, Instant requestedAt) {
        var trips = reply.getItemsList().stream().map(MarkerSnapshots::position).toList();
        var computedAt = instant(reply.hasComputedAt(), reply.getComputedAt());
        return new MarkerSnapshot(trips, computedAt != null ? computedAt : requestedAt);
    }

    private static TripPosition position(TripMarker marker) {
        return new TripPosition(
                marker.getLat(),
                marker.getLon(),
                text(marker.hasRouteId(), marker.getRouteId()),
                text(marker.hasRouteShortName(), marker.getRouteShortName()),
                number(marker.hasRouteType(), marker.getRouteType()),
                text(marker.hasTripId(), marker.getTripId()),
                text(marker.hasTripShortName(), marker.getTripShortName()),
                text(marker.hasStopName(), marker.getStopName()),
                number(marker.hasDelaySeconds(), marker.getDelaySeconds()),
                instant(marker.hasReachedAt(), marker.getReachedAt()),
                marker.getTripUpdateId());
    }

    private static @Nullable String text(boolean present, String value) {
        return present ? value : null;
    }

    private static @Nullable Integer number(boolean present, int value) {
        return present ? value : null;
    }

    private static @Nullable Instant instant(boolean present, Timestamp value) {
        return present && !(value.getSeconds() == 0 && value.getNanos() == 0)
                ? Instant.ofEpochSecond(value.getSeconds(), value.getNanos())
                : null;
    }
}
