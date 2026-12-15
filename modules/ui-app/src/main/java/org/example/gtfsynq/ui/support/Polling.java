package org.example.gtfsynq.ui.support;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.function.SerializableConsumer;
import com.vaadin.flow.shared.Registration;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/// Keeps a view refreshed while it is attached.
///
/// A poll interval belongs to the UI, not to the view: a view that sets one and is detached without
/// clearing it leaves the browser waking the server for a page that no longer shows that view. This
/// owns both ends of that — the interval and the poll listener — so a view says only how often and
/// what to run, and its detach path cannot forget the reset.
///
/// Both tasks run on the UI thread with the session held, so a load may read components and write
/// signals, but must hand the slow part to a background thread itself.
public final class Polling {

    private Polling() {}

    /// Runs {@code task} once when the owner attaches, then at every poll while it stays attached.
    ///
    /// @param owner the component whose attachment decides when to poll
    /// @param intervalMillis how often the browser polls, in milliseconds
    /// @param task what to run with the UI, on attach and at every poll
    public static void whileAttached(Component owner, int intervalMillis, SerializableConsumer<UI> task) {
        whileAttached(owner, intervalMillis, task, task);
    }

    /// Runs {@code onAttach} once when the owner attaches and {@code onPoll} at every poll.
    ///
    /// The two are separate for a view whose first load is not a refresh: a poll should not, for
    /// example, recount a table whose total it already knows.
    ///
    /// @param owner the component whose attachment decides when to poll
    /// @param intervalMillis how often the browser polls, in milliseconds
    /// @param onAttach what to run with the UI when the owner attaches
    /// @param onPoll what to run with the UI at every poll
    public static void whileAttached(
            Component owner, int intervalMillis, SerializableConsumer<UI> onAttach, SerializableConsumer<UI> onPoll) {
        // The registration belongs to the UI, which outlives the owner: it is made on attach and
        // dropped on detach, so each round trip through the layout starts from a clean UI.
        var pollListener = new AtomicReference<@Nullable Registration>();
        owner.addAttachListener(event -> {
            var ui = event.getUI();
            ui.setPollInterval(intervalMillis);
            pollListener.set(ui.addPollListener(poll -> onPoll.accept(ui)));
            onAttach.accept(ui);
        });
        owner.addDetachListener(event -> {
            var listener = pollListener.getAndSet(null);
            if (listener != null) {
                listener.remove();
            }
            event.getUI().setPollInterval(-1);
        });
    }
}
