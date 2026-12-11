package org.example.gtfsynq.ui.data;

import java.util.List;
import org.example.gtfsynq.shared.protocol.query.TripUpdate;

/// What the live trip table needs from the backend: its filter options and its pages.
///
/// The table and its data provider are components, so they talk to this port rather than to the
/// gRPC client that implements it. That keeps every backend detail — stubs, deadlines, the
/// translation of gRPC status codes into messages — behind {@code ui.client}, and lets a grid test
/// supply pages without starting a client.
public interface LiveTripSource {

    /// The feed ids the feed selector offers.
    List<String> feedIds();

    /// The agency names, either every agency or the ones of one feed.
    List<String> agencyNames(String feedId);

    /// One page of live trips.
    ///
    /// @param query the filters, page and sort order to apply
    /// @param withTotal whether to count the matching rows, the expensive half of the query; a row
    ///     page leaves it to the separate size query
    PagedResult<TripUpdate> tripUpdates(PageQuery query, boolean withTotal);
}
