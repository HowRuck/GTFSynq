package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;

/// One row from {@code static_stops}.
@RegisterForReflection
public record StopDto(
        String feedId,
        String stopId,
        String stopName,
        Double lat,
        Double lon,
        Integer locationType,
        String parentStation) {}
