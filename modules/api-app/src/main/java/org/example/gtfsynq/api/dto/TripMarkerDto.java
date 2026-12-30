package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.OffsetDateTime;

/// One live trip's position on the map.
///
/// Carries only what a marker needs, so plotting every trip does not transfer the full trip-update
/// row the paged table shows. Registered for reflection so jOOQ's record mapper can construct it
/// in native images.
@RegisterForReflection
public record TripMarkerDto(
        long tripUpdateId,
        double lat,
        double lon,
        String routeShortName,
        String tripShortName,
        String routeId,
        String tripId,
        Integer routeType,
        String stopName,
        Integer delaySeconds,
        OffsetDateTime reachedAt) {}
