package org.example.gtfsynq.ui.data;

/// What the live map needs from the backend: every trip that has a position, and the deadline its
/// query runs under so the map can bound its own loading state.
///
/// The map panel is a component, so it talks to this port rather than to the gRPC client that
/// implements it, and a test can render it against a fixed snapshot with no backend.
public interface MarkerSource {

    /// Every live trip that has a position; unpaged on purpose, because the map is an overview of
    /// the whole live set rather than a page of it.
    MarkerSnapshot tripMarkers();

    /// The deadline the marker query runs under, in seconds, so the panel can report a call that
    /// never answers.
    long markerDeadlineSeconds();
}
