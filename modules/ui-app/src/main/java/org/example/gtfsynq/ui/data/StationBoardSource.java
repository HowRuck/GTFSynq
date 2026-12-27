package org.example.gtfsynq.ui.data;

import java.time.Instant;
import java.util.List;

/// What a station board needs from the query backend: the board events at one merged stop
/// cluster's station family over a window — live predictions with the static schedule filling
/// the gaps of trips that are live.
///
/// The board is a view concern, so it talks to this port instead of the gRPC client that
/// implements it, which is what lets the board's load rules be tested without a backend.
public interface StationBoardSource {

    /// The board of one cluster over {@code [from, to)}, earliest first, at most {@code limit} rows.
    List<StationBoardRow> stationBoard(String stopUid, BoardDirection direction, Instant from, Instant to, int limit);
}
