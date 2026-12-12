package org.example.gtfsynq.ui.data;

import java.time.Instant;

/// One live trip at the last stop it has reached, with the labels the map's marker shows.
///
/// The map is drawn from these instead of the generated `TripMarker`, so the marker payload and the
/// rules over it never see a protobuf type, and a test builds a position without a message builder.
/// An absent value stays absent: protobuf cannot tell an unset label from an empty one, nor an unset
/// route type from `0`, and an unset instant arrives as the epoch.
///
/// @param routeType GTFS route type, which selects the marker's mode icon; null when the feed
///     publishes none
/// @param delaySeconds the trip's current delay; null when the feed supplies no time information
/// @param reachedAt predicted time at that stop, so a popup can say how long ago; null when absent
/// @param tripUpdateId the row that opens the same detail pane as a table row
public record TripPosition(
        double latitude,
        double longitude,
        String routeId,
        String routeShortName,
        Integer routeType,
        String tripId,
        String tripShortName,
        String stopName,
        Integer delaySeconds,
        Instant reachedAt,
        long tripUpdateId) {}
