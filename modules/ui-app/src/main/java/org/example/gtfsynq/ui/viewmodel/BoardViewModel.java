package org.example.gtfsynq.ui.viewmodel;

import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.example.gtfsynq.ui.data.BoardDirection;
import org.example.gtfsynq.ui.data.StationBoardRow;
import org.example.gtfsynq.ui.data.StationBoardSource;
import org.example.gtfsynq.ui.support.BackgroundLoads;
import org.jspecify.annotations.Nullable;

/// The station board's state and its load rules: which cluster is selected, which event time the
/// board reads, and the window each load covers.
///
/// The view binds the board grid to the state signal and owns only the controls; this class runs
/// the query on a background thread and decides what a reply means. A reply that arrives after
/// the selection moved on is dropped, so a slow answer for one station never lands under another
/// station's name, and a load asked for while one is running is repeated once instead of
/// stacking. Local signals are thread-safe, so the load writes its result from the background
/// thread and the view's effects wake up on the UI thread by themselves.
public final class BoardViewModel {

    /// The window every load covers, from the moment the load starts.
    public static final Duration WINDOW = Duration.ofHours(2);

    /// The most rows one board shows; with the window, this bounds the reply to one list.
    public static final int LIMIT = 50;

    /// What the board is showing.
    public sealed interface BoardState {

        /// No station is selected yet, so there is nothing to show.
        record Idle() implements BoardState {}

        /// A load is in flight; the previous rows stay on screen until the reply lands.
        record Loading() implements BoardState {}

        /// The rows to show, earliest first.
        record Loaded(List<StationBoardRow> rows) implements BoardState {

            /// Copies the rows so a caller cannot change the state through its list.
            public Loaded {
                rows = List.copyOf(rows);
            }
        }

        /// The query answered with no prediction in the window: a gap, not a failure.
        record Empty() implements BoardState {}

        /// The query failed. {@code message} is untranslated so the view can put it in a sentence.
        record Failed(String message) implements BoardState {}
    }

    private final StationBoardSource source;
    private final Executor executor;
    private final Clock clock;

    private final ValueSignal<BoardState> state = new ValueSignal<>(new BoardState.Idle());
    private final ValueSignal<String> stationName = new ValueSignal<>("");

    private final AtomicBoolean inFlight = new AtomicBoolean();
    private final AtomicBoolean repeat = new AtomicBoolean();

    /// Every load takes the next token; a reply only lands while its token is still the latest.
    private final AtomicLong requestToken = new AtomicLong();

    /// Read on the UI thread and on the background thread that repeats a load, so volatile.
    private volatile @Nullable String stopUid;
    private volatile BoardDirection direction = BoardDirection.DEPARTURES;

    public BoardViewModel(StationBoardSource source) {
        this(source, BackgroundLoads.executor(), Clock.systemUTC());
    }

    /// @param executor where the query runs; a test passes one that runs it on the calling thread
    /// @param clock the instant a window starts at; a test pins it
    BoardViewModel(StationBoardSource source, Executor executor, Clock clock) {
        this.source = source;
        this.executor = executor;
        this.clock = clock;
    }

    /// What the board is showing.
    public Signal<BoardState> board() {
        return state;
    }

    /// The selected station's name, for the board's heading; empty before the first selection.
    public Signal<String> stationName() {
        return stationName;
    }

    /// Selects a station and loads its board. A reply for the previous station must not land.
    public void selectStation(String stopUid, String name) {
        this.stopUid = stopUid;
        stationName.set(name);
        requestToken.incrementAndGet();
        load();
    }

    /// Clears the selection back to the prompt state; a reply for the cleared station must not land.
    public void clearStation() {
        stopUid = null;
        stationName.set("");
        requestToken.incrementAndGet();
        state.set(new BoardState.Idle());
    }

    /// Reads the other event time and loads again.
    public void setDirection(BoardDirection direction) {
        this.direction = direction;
        requestToken.incrementAndGet();
        load();
    }

    /// Starts a load for the selected station. Called from the UI thread — a selection, a
    /// direction change, a refresh click — and from the background thread that repeats one. A
    /// load asked for while one is running is repeated once it finishes, because it may be the
    /// user moving on.
    public void load() {
        var uid = stopUid;
        if (uid == null) {
            return;
        }
        if (!inFlight.compareAndSet(false, true)) {
            repeat.set(true);
            return;
        }
        var token = requestToken.incrementAndGet();
        var dir = direction;
        var from = clock.instant();
        state.set(new BoardState.Loading());
        executor.execute(() -> query(token, uid, dir, from, from.plus(WINDOW)));
    }

    private void query(long token, String uid, BoardDirection dir, Instant from, Instant to) {
        try {
            var rows = source.stationBoard(uid, dir, from, to, LIMIT);
            if (token == requestToken.get()) {
                state.set(rows.isEmpty() ? new BoardState.Empty() : new BoardState.Loaded(rows));
            }
        } catch (RuntimeException e) {
            if (token == requestToken.get()) {
                state.set(new BoardState.Failed(message(e)));
            }
        } finally {
            inFlight.set(false);
            if (repeat.getAndSet(false)) {
                load();
            }
        }
    }

    private static String message(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
