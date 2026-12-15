package org.example.gtfsynq.ui.client;

import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.example.gtfsynq.shared.protocol.query.StopTimeUpdate;
import org.example.gtfsynq.ui.data.StopRow;
import org.example.gtfsynq.ui.data.StopRow.StopEvent;
import org.jspecify.annotations.Nullable;

/// Translates the query API's stop time updates into the console's own stop rows.
///
/// The one place that reads the presence flags of a stop time update, so the timeline, the map and
/// the columns never see a protobuf type: protobuf cannot tell an absent stop id from an empty one,
/// and an unset timestamp arrives as the epoch, both of which must stay absent in the row.
final class StopRows {

    /// The feed's relationship value for a stop the vehicle will not call at.
    private static final String SKIPPED = "SKIPPED";

    private StopRows() {}

    static StopRow of(StopTimeUpdate message) {
        return new StopRow(
                message.getStopSequence(),
                text(message.hasStopId(), message.getStopId()),
                text(message.hasAssignedStopId(), message.getAssignedStopId()),
                text(message.hasStopName(), message.getStopName()),
                new StopEvent(
                        instant(message.hasArrivalTime(), message.getArrivalTime()),
                        instant(message.hasScheduledArrivalTime(), message.getScheduledArrivalTime()),
                        number(message.hasArrivalDelay(), message.getArrivalDelay())),
                new StopEvent(
                        instant(message.hasDepartureTime(), message.getDepartureTime()),
                        instant(message.hasScheduledDepartureTime(), message.getScheduledDepartureTime()),
                        number(message.hasDepartureDelay(), message.getDepartureDelay())),
                message.getRealtime(),
                SKIPPED.equals(message.getScheduleRelationship()),
                number(message.hasStopLat(), message.getStopLat()),
                number(message.hasStopLon(), message.getStopLon()));
    }

    private static @Nullable String text(boolean present, String value) {
        return present ? value : null;
    }

    private static @Nullable Instant instant(boolean present, Timestamp value) {
        return present && !(value.getSeconds() == 0 && value.getNanos() == 0)
                ? Instant.ofEpochSecond(value.getSeconds(), value.getNanos())
                : null;
    }

    private static @Nullable Integer number(boolean present, int value) {
        return present ? value : null;
    }

    private static @Nullable Double number(boolean present, double value) {
        return present ? value : null;
    }
}
