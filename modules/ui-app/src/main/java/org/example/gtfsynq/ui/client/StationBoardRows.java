package org.example.gtfsynq.ui.client;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.List;
import org.example.gtfsynq.shared.protocol.query.StationBoardEntry;
import org.example.gtfsynq.ui.data.StationBoardRow;
import org.jspecify.annotations.Nullable;

/// Translates the query API's station board messages into the console's own rows.
///
/// The one place that reads the generated presence flags and timestamp fields for the board, so
/// no component, no view and no ViewModel sees a protobuf type: a schema change stops at the
/// client.
final class StationBoardRows {

    private StationBoardRows() {}

    static List<StationBoardRow> of(List<StationBoardEntry> messages) {
        return messages.stream().map(StationBoardRows::of).toList();
    }

    private static StationBoardRow of(StationBoardEntry message) {
        return new StationBoardRow(
                message.getTripUpdateId(),
                message.getFeedId(),
                text(message.hasTripId(), message.getTripId()),
                text(message.hasRouteId(), message.getRouteId()),
                text(message.hasRouteShortName(), message.getRouteShortName()),
                message.getStopId(),
                text(message.hasStopName(), message.getStopName()),
                message.getStopSequence(),
                instant(message.getEventTime()),
                instant(message.hasScheduledTime(), message.getScheduledTime()),
                message.hasDelaySeconds() ? message.getDelaySeconds() : null,
                message.getDelayBackfilled(),
                message.getScheduleRelationship(),
                text(message.hasDestination(), message.getDestination()),
                text(message.hasAgencyName(), message.getAgencyName()));
    }

    private static @Nullable String text(boolean present, String value) {
        return present ? value : null;
    }

    private static Instant instant(Timestamp value) {
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }

    private static @Nullable Instant instant(boolean present, Timestamp value) {
        return present && !(value.getSeconds() == 0 && value.getNanos() == 0)
                ? Instant.ofEpochSecond(value.getSeconds(), value.getNanos())
                : null;
    }
}
