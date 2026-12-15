package org.example.gtfsynq.ui.client;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;
import org.example.gtfsynq.ui.data.TripRow;
import org.jspecify.annotations.Nullable;

/// Translates the query API's live trip messages into the console's own row.
///
/// The one place that reads the generated presence flags and timestamp fields, so no component, no
/// view and no ViewModel sees a protobuf type: a schema change stops at the client.
final class TripRows {

    private TripRows() {}

    static TripRow of(TripUpdate message) {
        return new TripRow(
                message.getTripUpdateId(),
                message.getFeedId(),
                text(message.hasTripId(), message.getTripId()),
                text(message.hasTripShortName(), message.getTripShortName()),
                text(message.hasRouteId(), message.getRouteId()),
                text(message.hasRouteShortName(), message.getRouteShortName()),
                text(message.hasRouteLongName(), message.getRouteLongName()),
                text(message.hasAgencyName(), message.getAgencyName()),
                message.hasRouteType() ? message.getRouteType() : null,
                text(message.hasStartDate(), message.getStartDate()),
                text(message.hasStartTime(), message.getStartTime()),
                message.hasCurrentDelay() ? message.getCurrentDelay() : null,
                instant(message.hasLastSeenAt(), message.getLastSeenAt()),
                instant(message.hasScheduledStartAt(), message.getScheduledStartAt()),
                instant(message.hasLastStopAt(), message.getLastStopAt()));
    }

    private static @Nullable String text(boolean present, String value) {
        return present ? value : null;
    }

    private static @Nullable Instant instant(boolean present, Timestamp value) {
        return present && !(value.getSeconds() == 0 && value.getNanos() == 0)
                ? Instant.ofEpochSecond(value.getSeconds(), value.getNanos())
                : null;
    }
}
