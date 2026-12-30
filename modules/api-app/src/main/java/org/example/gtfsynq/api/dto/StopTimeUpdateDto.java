package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.OffsetDateTime;

/// One current stop time update of a live trip.
@RegisterForReflection
public record StopTimeUpdateDto(
        long tripUpdateId,
        int stopSequence,
        String stopId,
        OffsetDateTime arrivalTime,
        Integer arrivalDelay,
        OffsetDateTime scheduledArrivalTime,
        OffsetDateTime departureTime,
        Integer departureDelay,
        OffsetDateTime scheduledDepartureTime,
        String scheduleRelationship,
        String assignedStopId,
        String stopName,
        Double lat,
        Double lon,
        OffsetDateTime lastSeenAt,
        boolean realtime) {}
