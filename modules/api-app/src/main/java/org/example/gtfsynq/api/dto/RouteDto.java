package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;

/// One row from {@code static_routes}.
@RegisterForReflection
public record RouteDto(
        String feedId,
        String routeId,
        String shortName,
        String longName,
        int routeType,
        String color,
        String textColor) {}
