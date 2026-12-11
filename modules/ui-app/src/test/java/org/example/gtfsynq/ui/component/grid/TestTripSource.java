package org.example.gtfsynq.ui.component.grid;

import java.util.List;
import org.example.gtfsynq.ui.data.LiveTripSource;
import org.example.gtfsynq.ui.data.PageQuery;
import org.example.gtfsynq.ui.data.PagedResult;
import org.example.gtfsynq.ui.data.TripRow;

/// A live trip source with no backend behind it.
///
/// The grid tests only build the table: they assert its columns, its sizing and its filters, and
/// never let it read a page. An empty source says exactly that, where a real client would promise a
/// backend the test does not have.
final class TestTripSource implements LiveTripSource {

    static final TestTripSource EMPTY = new TestTripSource();

    @Override
    public List<String> feedIds() {
        return List.of();
    }

    @Override
    public List<String> agencyNames(String feedId) {
        return List.of();
    }

    @Override
    public PagedResult<TripRow> tripUpdates(PageQuery query, boolean withTotal) {
        return new PagedResult<>(List.of(), 0);
    }

    @Override
    public TripRow tripRow(long tripUpdateId) {
        return TripRow.stub(tripUpdateId);
    }
}
