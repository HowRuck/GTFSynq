package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.OffsetDateTime;

/// One row of a station board: a live prediction, or the scheduled time filling a gap the feed
/// left, at one member stop of the merged cluster, with the line name resolved from the static
/// schedule. The event time is the departure or arrival the board was asked for, delay included
/// when a live prediction carries one. The destination is the name of the trip's last scheduled
/// stop, absent when the trip has no static stop times.
@RegisterForReflection
public record StationBoardEntryDto(
        long tripUpdateId,
        String feedId,
        String tripId,
        String routeId,
        String routeShortName,
        String stopId,
        String stopName,
        int stopSequence,
        OffsetDateTime eventTime,
        OffsetDateTime scheduledTime,
        Integer delaySeconds,
        String scheduleRelationship,
        String destination,
        String agencyName) {}
