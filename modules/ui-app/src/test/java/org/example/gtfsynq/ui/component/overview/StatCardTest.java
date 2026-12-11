package org.example.gtfsynq.ui.component.overview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.signals.local.ValueSignal;
import java.util.ArrayDeque;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import org.example.gtfsynq.ui.format.UiFormat;
import org.example.gtfsynq.ui.support.TestUi;
import org.junit.jupiter.api.Test;

/// The card is driven by signals now, so what used to be "call show() and look" is "write a signal
/// and let the card react": the first value appears without a change line, later ones count up and
/// state the difference, and a missing value falls back to the placeholder.
class StatCardTest {

    @Test
    void theFirstCountAppearsWithoutAChangeLine() {
        withCard(card -> {
            var count = new ValueSignal<StatCard.Count>(null);
            card.bindCount(count);

            assertEquals(UiFormat.NOT_AVAILABLE, value(card).getText(), "nothing has loaded yet");

            count.set(new StatCard.Count(1200, "1,200"));

            assertEquals("1,200", value(card).getText(), "the first value needs no count-up");
            assertFalse(change(card).isVisible(), "there is no previous value to compare against");
        });
    }

    @Test
    void aLaterCountCountsUpAndStatesTheChange() {
        withCard(card -> {
            var count = new ValueSignal<StatCard.Count>(null);
            card.bindCount(count);

            count.set(new StatCard.Count(1_200, "1,200"));
            count.set(new StatCard.Count(1_250, "1,250"));

            assertTrue(change(card).isVisible(), "a changed count states the difference");
            assertTrue(change(card).hasClassName("stat-change-up"), "the count grew");
        });
    }

    @Test
    void anUnchangedCountSaysSoInsteadOfGrowingAnArrow() {
        withCard(card -> {
            // A poll that finds the same number is still a poll: it compares equal to the previous
            // value, so the signal is told that every reading is a new one, which is how the view
            // writes its snapshot (it records when it was polled).
            var count = new ValueSignal<StatCard.Count>(null, (before, after) -> false);
            card.bindCount(count);

            count.set(new StatCard.Count(10, "10"));
            count.set(new StatCard.Count(10, "10"));

            assertTrue(change(card).hasClassName("stat-change-none"), "a poll that changed nothing says so");
        });
    }

    @Test
    void aTextValueCarriesItsToneAndHidesTheChangeLine() {
        withCard(card -> {
            var text = new ValueSignal<StatCard.Text>(null);
            card.bindText(text);

            text.set(new StatCard.Text("4 min ago", "warning"));

            assertEquals("4 min ago", value(card).getText());
            assertTrue(value(card).hasClassName("stat-tone-warning"), "the tone colours the value");
            assertFalse(change(card).isVisible(), "a text value has no delta");
        });
    }

    @Test
    void theDetailLineShowsOnlyWhileItHasText() {
        withCard(card -> {
            var detail = new ValueSignal<String>(null);
            card.bindDetail(detail);
            var line = (Span) child(card, "stat-detail");

            assertFalse(line.isVisible(), "an empty detail leaves the card compact");

            detail.set("12 healthy · 1 warning · 0 error");

            assertTrue(line.isVisible());
            assertEquals("12 healthy · 1 warning · 0 error", line.getText());

            detail.set("");

            assertFalse(line.isVisible(), "an empty summary hides the line again");
        });
    }

    @Test
    void aBindingCreatedBeforeTheCardIsAttachedCatchesUpOnAttach() {
        // A view binds its cards in its constructor, before it is attached, so the first value can
        // arrive while the card is still detached.
        try (var ui = new TestUi()) {
            var card = new StatCard("Live trips");
            var count = new ValueSignal<StatCard.Count>(null);
            card.bindCount(count);

            count.set(new StatCard.Count(42, "42"));

            ui.show(card);

            assertEquals("42", value(card).getText(), "the value that arrived while detached is shown");
        }
    }

    /// A card shown on a UI that is current and holds its session lock, as in a request: a signal
    /// write only reaches an attached card under those conditions.
    private static void withCard(Consumer<StatCard> assertions) {
        try (var ui = new TestUi()) {
            assertions.accept(ui.show(new StatCard("Live trips")));
        }
    }

    private static Span value(StatCard card) {
        return (Span) child(card, "stat-value");
    }

    private static Div change(StatCard card) {
        return (Div) child(card, "stat-change");
    }

    /// The first descendant with the class.
    private static Component child(Component root, String className) {
        var pending = new ArrayDeque<Component>();
        pending.add(root);
        while (!pending.isEmpty()) {
            var current = pending.remove();
            if (current.hasClassName(className)) {
                return current;
            }
            current.getChildren().forEach(pending::add);
        }
        throw new NoSuchElementException(className);
    }
}
