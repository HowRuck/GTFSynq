package org.example.gtfsynq.ui.data;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// What the live trip table needs from the backend: its filter options, its pages, and one trip by
/// id for the detail pane.
///
/// The table, its data provider and its detail pane are components, so they talk to this port
/// rather than to the gRPC client that implements it. The rows are the console's own {@link TripRow}
/// rather than the generated message, so a schema change stops at the client.
public interface LiveTripSource {

    /// The feed ids the feed selector offers.
    List<String> feedIds();

    /// The agency names, either every agency or the ones of one feed.
    List<String> agencyNames(@Nullable String feedId);

    /// One page of live trips.
    ///
    /// @param query the filters, page and sort order to apply
    /// @param withTotal whether to count the matching rows, the expensive half of the query; a row
    ///     page leaves it to the separate size query
    PagedResult<TripRow> tripUpdates(PageQuery query, boolean withTotal);

    /// One live trip by its update id, for a pane that opens from a map marker.
    TripRow tripRow(long tripUpdateId);
}
