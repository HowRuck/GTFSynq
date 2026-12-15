package org.example.gtfsynq.ui.data;

import org.jspecify.annotations.Nullable;

/// One page request for a table view.
///
/// Blank filters mean "all"; the backend applies the same three-character minimum search rule as
/// the REST API. The optional enum filters are independent of the view that issues the query: each
/// client method forwards only those its backend endpoint understands.
public record PageQuery(
        @Nullable String feedId,
        String search,
        @Nullable String agency,
        @Nullable String route,
        @Nullable Integer routeType,
        @Nullable Integer directionId,
        @Nullable Integer locationType,
        int page,
        int size,
        String sort,
        boolean descending) {

    public PageQuery {
        feedId = feedId == null || feedId.isBlank() ? null : feedId;
        search = search == null ? "" : search.strip();
        sort = sort == null ? "" : sort;
    }

    public String direction() {
        return descending ? "desc" : "asc";
    }
}
