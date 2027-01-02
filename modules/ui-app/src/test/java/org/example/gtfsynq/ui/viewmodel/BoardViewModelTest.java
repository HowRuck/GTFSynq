package org.example.gtfsynq.ui.viewmodel;

import static org.assertj.core.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.example.gtfsynq.ui.data.BoardDirection;
import org.example.gtfsynq.ui.data.StationBoardRow;
import org.example.gtfsynq.ui.data.StationBoardSource;
import org.example.gtfsynq.ui.viewmodel.BoardViewModel.BoardState;
import org.junit.jupiter.api.Test;

/// The board's load rules, without a UI: the window a load covers, what a reply means, a late
/// reply for a previous selection dropped, and a load asked for mid-flight repeated once.
class BoardViewModelTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void nothingLoadsBeforeAStationIsSelected() {
        var source = new FakeSource(_ -> List.of(row("A")));
        var model = model(source);

        model.load();

        assertThat(model.board().peek()).as("no station, no board").isInstanceOf(BoardState.Idle.class);
        assertThat(source.calls).as("no station, no query").isEmpty();
    }

    @Test
    void selectingAStationLoadsItsBoardOverTheWindow() {
        var source = new FakeSource(_ -> List.of(row("A")));
        var model = model(source);

        model.selectStation("uid-1", "Central");

        assertThat(source.calls)
                .as("one query for the selected cluster")
                .containsExactly(new FakeSource.Call(
                        "uid-1",
                        BoardDirection.DEPARTURES,
                        NOW,
                        NOW.plus(BoardViewModel.WINDOW),
                        BoardViewModel.LIMIT));
        assertThat(model.board().peek()).isEqualTo(new BoardState.Loaded(List.of(row("A"))));
        assertThat(model.stationName().peek()).isEqualTo("Central");
    }

    @Test
    void anEmptyReplyIsAGapNotAFailure() {
        var model = model(new FakeSource(_ -> List.of()));

        model.selectStation("uid-1", "Central");

        assertThat(model.board().peek()).isEqualTo(new BoardState.Empty());
    }

    @Test
    void aFailureIsReportedWithItsMessage() {
        var model = model(new FakeSource(_ -> {
            throw new IllegalStateException("backend answered 503");
        }));

        model.selectStation("uid-1", "Central");

        assertThat(model.board().peek()).isEqualTo(new BoardState.Failed("backend answered 503"));
    }

    @Test
    void switchingDirectionReloadsTheOtherEventTime() {
        var source = new FakeSource(_ -> List.of(row("A")));
        var model = model(source);
        model.selectStation("uid-1", "Central");

        model.setDirection(BoardDirection.ARRIVALS);

        assertThat(source.calls)
                .as("the second query reads arrivals over a fresh window")
                .containsExactly(
                        new FakeSource.Call(
                                "uid-1",
                                BoardDirection.DEPARTURES,
                                NOW,
                                NOW.plus(BoardViewModel.WINDOW),
                                BoardViewModel.LIMIT),
                        new FakeSource.Call(
                                "uid-1",
                                BoardDirection.ARRIVALS,
                                NOW,
                                NOW.plus(BoardViewModel.WINDOW),
                                BoardViewModel.LIMIT));
    }

    @Test
    void aLateReplyForAPreviousSelectionIsDropped() {
        var queue = new ArrayDeque<Runnable>();
        var source = new FakeSource(call -> List.of(row(call.stopUid())));
        var model = new BoardViewModel(source, queue::add, CLOCK);

        model.selectStation("uid-A", "Alpha");
        model.selectStation("uid-B", "Beta");
        assertThat(model.board().peek()).as("the first load is still in flight").isInstanceOf(BoardState.Loading.class);

        queue.poll().run();
        assertThat(model.board().peek()).as("Alpha's late reply never lands").isInstanceOf(BoardState.Loading.class);

        queue.poll().run();
        assertThat(model.board().peek())
                .as("Beta's reply is the one that lands")
                .isEqualTo(new BoardState.Loaded(List.of(row("uid-B"))));
        assertThat(model.stationName().peek()).isEqualTo("Beta");
    }

    @Test
    void clearingTheStationReturnsToThePromptState() {
        var queue = new ArrayDeque<Runnable>();
        var source = new FakeSource(_ -> List.of(row("A")));
        var model = new BoardViewModel(source, queue::add, CLOCK);
        model.selectStation("uid-1", "Central");
        queue.poll().run();
        assertThat(model.board().peek()).isInstanceOf(BoardState.Loaded.class);

        model.clearStation();

        assertThat(model.board().peek())
                .as("the board returns to the prompt state")
                .isInstanceOf(BoardState.Idle.class);
        assertThat(model.stationName().peek()).isEmpty();
        model.load();
        assertThat(source.calls).as("no station, no further query").hasSize(1);
    }

    @Test
    void aLoadAskedMidFlightIsRepeatedOnce() {
        var queue = new ArrayDeque<Runnable>();
        var source = new FakeSource(_ -> List.of(row("A")));
        var model = new BoardViewModel(source, queue::add, CLOCK);
        model.selectStation("uid-1", "Central");

        model.load();
        assertThat(queue).as("the running load is not stacked").hasSize(1);

        queue.poll().run();
        assertThat(queue).as("the asked load runs once the first finishes").hasSize(1);
        queue.poll().run();

        assertThat(source.calls).as("two loads, two queries").hasSize(2);
        assertThat(model.board().peek()).isEqualTo(new BoardState.Loaded(List.of(row("A"))));
    }

    private static BoardViewModel model(StationBoardSource source) {
        return new BoardViewModel(source, Runnable::run, CLOCK);
    }

    private static StationBoardRow row(String line) {
        return new StationBoardRow(
                1L,
                "feed",
                "trip",
                "route",
                line,
                "stop",
                "Stop",
                1,
                NOW,
                NOW,
                0,
                false,
                "SCHEDULED",
                "Destination",
                null);
    }

    /// Records every call and answers through the given responder.
    private static final class FakeSource implements StationBoardSource {

        record Call(String stopUid, BoardDirection direction, Instant from, Instant to, int limit) {}

        private final Function<Call, List<StationBoardRow>> responder;
        private final List<Call> calls = new ArrayList<>();

        private FakeSource(Function<Call, List<StationBoardRow>> responder) {
            this.responder = responder;
        }

        @Override
        public List<StationBoardRow> stationBoard(
                String stopUid, BoardDirection direction, Instant from, Instant to, int limit) {
            var call = new Call(stopUid, direction, from, to, limit);
            calls.add(call);
            return responder.apply(call);
        }
    }
}
