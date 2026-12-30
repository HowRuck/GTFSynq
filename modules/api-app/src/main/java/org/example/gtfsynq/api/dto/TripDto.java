package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;

/// One row from {@code static_trips}.
@RegisterForReflection
public record TripDto(String feedId, String tripId, String routeId, String serviceId, Integer directionId) {}
