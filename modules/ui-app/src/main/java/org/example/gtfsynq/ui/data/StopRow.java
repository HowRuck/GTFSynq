package org.example.gtfsynq.ui.data;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/// One stop of a trip's schedule with the feed's prediction layered on it.
///
/// The timeline, the map path and the stop columns read this instead of the generated
/// `StopTimeUpdate`, so a schema change stops at the client that maps it and a test builds a row
/// without a protobuf builder. An absent value stays absent: a static stop has only scheduled times,
/// a feed that publishes delays has no predicted instant, and protobuf's epoch timestamp counts as
/// "the feed did not say".
public record StopRow(
        int sequence,
        @Nullable String stopId,
        @Nullable String assignedStopId,
        @Nullable String stopName,
        StopEvent arrival,
        StopEvent departure,
        boolean realtime,
        boolean skipped,
        @Nullable Double latitude,
        @Nullable Double longitude) {

    /// The id that identifies the stop: the one from the static schedule, or the one the realtime
    /// feed assigned to a stop it added.
    public @Nullable String id() {
        return stopId != null ? stopId : assignedStopId;
    }

    /// Whether the static schedule placed the stop, so the map can draw the trip path through it.
    public boolean hasPosition() {
        return latitude != null && longitude != null;
    }

    /// The delay this stop reports, preferring the arrival over the departure.
    public @Nullable Integer delay() {
        return arrival.delay() != null ? arrival.delay() : departure.delay();
    }

    /// The best available time for the stop: the live prediction, the scheduled time shifted by the
    /// reported delay, or the bare scheduled time, at each step before the departure falls back
    /// further than the arrival.
    ///
    /// The timeline decides which stop the trip has reached from this, and a feed that publishes
    /// only delays still gets a usable order.
    public @Nullable Instant bestTime() {
        var predicted = first(arrival.predicted(), departure.predicted());
        if (predicted != null) {
            return predicted;
        }
        var shifted = first(arrival.shifted(), departure.shifted());
        if (shifted != null) {
            return shifted;
        }
        return first(arrival.scheduled(), departure.scheduled());
    }

    private static @Nullable Instant first(@Nullable Instant before, @Nullable Instant after) {
        return before != null ? before : after;
    }

    /// One predicted stop event — an arrival or a departure — with the schedule it belongs to.
    ///
    /// Feeds differ in what they publish: some send a predicted instant, some only a delay against
    /// the schedule, some neither, and the row shows whichever of the three it has.
    public record StopEvent(
            @Nullable Instant predicted,
            @Nullable Instant scheduled,
            @Nullable Integer delay) {

        /// The scheduled time moved by the reported delay, or null when one of the two is missing.
        public @Nullable Instant shifted() {
            return scheduled != null && delay != null ? scheduled.plusSeconds(delay) : null;
        }

        /// The time to show for this event: the prediction, the shifted schedule, or the schedule.
        public @Nullable Instant time() {
            if (predicted != null) {
                return predicted;
            }
            var shifted = shifted();
            return shifted != null ? shifted : scheduled;
        }
    }
}
