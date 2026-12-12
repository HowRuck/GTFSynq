package org.example.gtfsynq.ui.viewmodel;

import java.util.Optional;
import org.example.gtfsynq.ui.data.TripRow;
import org.jspecify.annotations.Nullable;

/// The live view's detail pane: which trip it shows, and which reply may still fill it.
///
/// Two things race here. A trip picked from a map popup arrives in two steps — the id opens the
/// pane, the row follows — and a poll reloads the open trip's stop times; either reply can arrive
/// after the user selected something else. The pane therefore numbers both kinds of request and
/// drops a reply whose token is stale. It also remembers whether a timeline has ever reached the
/// pane, so a failed poll over a good timeline is a notification instead of a blank pane.
///
/// Every method runs on the UI thread: tokens are taken there, and a reply checks its token inside
/// `UI.access`. The pane itself, the dialog and the splitter are the view's, not this model's.
public final class DetailViewModel {

    /// The trip the pane shows, or null while it is closed.
    private @Nullable TripRow trip;

    /// Bumped by every selection, so a popup lookup for a trip the user already left is dropped.
    private long lookupRequest;

    /// Bumped by every stop-time load, so a slow reply cannot overwrite a newer selection.
    private long detailRequest;

    /// Whether a timeline has been shown for the current selection.
    private boolean hasTimeline;

    /// The last failure the user was told about, so the same one is not repeated every poll.
    private @Nullable String lastReportedError;

    /// The trip the pane shows, or empty while it is closed.
    public Optional<TripRow> selection() {
        return Optional.ofNullable(trip);
    }

    /// Starts a lookup of a trip picked from the map, superseding any older one.
    ///
    /// @return the token to hand back to {@link #acceptsLookup}
    public long beginLookup() {
        return ++lookupRequest;
    }

    /// Whether a lookup reply still belongs to the trip the user selected last.
    public boolean acceptsLookup(long request) {
        return request == lookupRequest;
    }

    /// Opens the pane on a trip before its stop times have arrived.
    ///
    /// Clears what the previous selection knew, so its timeline and its reported failure cannot
    /// carry over to a trip the user has just opened.
    public void show(TripRow trip) {
        this.trip = trip;
        hasTimeline = false;
        lastReportedError = null;
    }

    /// Starts loading the selected trip's stop times, superseding any older load.
    ///
    /// @return the token to hand back to {@link #acceptsDetail}
    public long beginDetail() {
        return ++detailRequest;
    }

    /// Whether a stop-time reply still belongs to the current selection.
    public boolean acceptsDetail(long request) {
        return request == detailRequest;
    }

    /// Whether the pane has already shown a timeline for the current selection.
    public boolean showsTimeline() {
        return hasTimeline;
    }

    /// Records that a timeline reached the pane, which also clears the failure memory: the next
    /// failure is news again.
    public void timelineShown() {
        hasTimeline = true;
        lastReportedError = null;
    }

    /// Records a failure the pane kept its timeline through.
    ///
    /// @return whether the user should be told, which is the first time this message arrives
    /// @param message the failure to report
    public boolean reportError(String message) {
        if (message.equals(lastReportedError)) {
            return false;
        }
        lastReportedError = message;
        return true;
    }

    /// Closes the pane and drops both kinds of reply still on the way.
    public void close() {
        trip = null;
        hasTimeline = false;
        ++lookupRequest;
        ++detailRequest;
    }
}
