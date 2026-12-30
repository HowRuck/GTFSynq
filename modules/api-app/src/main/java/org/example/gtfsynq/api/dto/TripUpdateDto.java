package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;

/// A live trip update, joining the hot table with its metadata and static display names.
/// Registered for reflection so jOOQ's record mapper can construct it in native images.
@RegisterForReflection
public record TripUpdateDto(
        long tripUpdateId,
        String feedId,
        OffsetDateTime feedTs,
        OffsetDateTime lastSeenAt,
        String entityId,
        String tripId,
        String routeId,
        LocalDate startDate,
        LocalTime startTime,
        int stopTimeUpdateCount,
        Integer currentDelay,
        String tripShortName,
        String routeShortName,
        String routeLongName,
        String agencyName,
        Integer routeType,
        Double latestStopLat,
        Double latestStopLon,
        String latestStopName,
        OffsetDateTime scheduledStartAt,
        OffsetDateTime lastStopAt) {}
