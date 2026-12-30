package org.example.gtfsynq.api.dto;

import io.quarkus.runtime.annotations.RegisterForReflection;

/// One row from {@code stop_clusters}: a physical stop merged across feeds, with its canonical
/// member and the number of feeds and feed-local stops in the cluster.
@RegisterForReflection
public record StopClusterDto(
        String stopUid,
        String stopName,
        Double lat,
        Double lon,
        String canonicalFeed,
        String canonicalStopId,
        int feedCount,
        long memberCount) {}
