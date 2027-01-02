package org.example.gtfsynq.ui.component;

import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.signals.Signal;
import com.vaadin.flow.signals.local.ValueSignal;
import java.time.Duration;
import java.time.Instant;

/// A quiet "Updated Ns ago" indicator for data that refreshes in the background.
///
/// The view calls {@link #markRefreshed()} after each background load; the label recomputes from
/// the stored instant. The text only changes when a refresh lands, so between polls it shows the
/// age of the last refresh rather than ticking every second — the next poll updates it.
public final class LastRefresh extends Span {

    private static final Duration SECONDS_LABEL_LIMIT = Duration.ofMinutes(2);

    private final ValueSignal<Instant> lastRefresh = new ValueSignal<>(null);

    public LastRefresh() {
        addClassName("last-refresh");
        setVisible(false);
        Signal.effect(this, () -> apply(lastRefresh.get()));
    }

    /// Records that the data was just refreshed; the label updates to "Updated 0s ago".
    public void markRefreshed() {
        lastRefresh.set(Instant.now());
    }

    private void apply(Instant instant) {
        if (instant == null) {
            setVisible(false);
            return;
        }
        setVisible(true);
        var age = Duration.between(instant, Instant.now());
        var seconds = Math.max(0, age.toSeconds());
        var text = age.compareTo(SECONDS_LABEL_LIMIT) < 0
                ? getTranslation("lastRefresh.seconds", seconds)
                : getTranslation("lastRefresh.minutes", age.toMinutes());
        setText(text);
    }
}
