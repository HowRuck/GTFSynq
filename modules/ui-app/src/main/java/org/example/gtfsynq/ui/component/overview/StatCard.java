package org.example.gtfsynq.ui.component.overview;

import com.vaadin.flow.component.card.Card;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.signals.Signal;
import org.example.gtfsynq.ui.format.UiFormat;

/// Overview KPI card that counts up to each new value and states the change since the previous one.
///
/// The card is driven by signals: the view binds what the card shows and the card reacts, so a
/// background load writes one value and every card updates through its own effect, on the UI thread.
/// The count-up runs in the browser so it can check the reduced-motion preference; the server only
/// sends the target value.
public class StatCard extends Card {

    /// A count to display. {@code value} drives the count-up and the change line, while {@code text}
    /// is what the browser ends on, so a locale can format the number while it stays comparable.
    /// A {@code null} count means nothing has loaded yet and shows the placeholder.
    public record Count(long value, String text) {}

    /// A text value and the tone that colours it: {@code ok}, {@code warning} or {@code error}.
    public record Text(String text, String tone) {}

    private static final String COUNT_UP = """
        const from = $0;
        const to = $1;
        const finalText = $2;
        const token = (this.countUpToken || 0) + 1;
        this.countUpToken = token;
        if (from === to || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
            this.textContent = finalText;
            return;
        }
        const start = performance.now();
        const frame = (now) => {
            if (token !== this.countUpToken) {
                return;
            }
            const t = Math.min(1, (now - start) / 450);
            const eased = 1 - Math.pow(1 - t, 3);
            this.textContent = t < 1
                ? Math.round(from + (to - from) * eased).toLocaleString()
                : finalText;
            if (t < 1) {
                requestAnimationFrame(frame);
            }
        };
        requestAnimationFrame(frame);
        """;

    private static final String VALUE_CLASS = "stat-value";

    private final Span amount = new Span(UiFormat.NOT_AVAILABLE);

    private final Span detail = new Span();

    private final Div change = new Div();

    private Long shown;

    public StatCard(String label) {
        var title = new Span(label);
        title.addClassName("stat-label");
        amount.addClassName(VALUE_CLASS);
        detail.addClassName("stat-detail");
        detail.setVisible(false);
        change.addClassName("stat-change");
        change.setVisible(false);

        var content = new VerticalLayout(title, amount, detail, change);
        content.setPadding(false);
        content.setSpacing(false);
        add(content);
    }

    /// Binds a count. The first value appears at once; later values count up from the previous one
    /// and update the change line.
    ///
    /// The binding lives as long as the card and is inactive while the card is detached, so the view
    /// does not manage it. It runs once per new signal value, so a poll that found the same number
    /// still has to be a new value to be redrawn: the overview's snapshot is, since it records when
    /// it was polled, and the change line can then say that nothing changed.
    public void bindCount(Signal<Count> count) {
        Signal.effect(this, () -> applyCount(count.get()));
    }

    /// Binds a text value, such as a relative time, coloured by its tone; no count-up or change line.
    public void bindText(Signal<Text> text) {
        Signal.effect(this, () -> applyText(text.get()));
    }

    /// Binds the line of detail under the value, such as a breakdown; an empty text hides it.
    public void bindDetail(Signal<String> text) {
        detail.bindText(text);
        detail.bindVisible(text.map(value -> value != null && !value.isEmpty()));
    }

    private void applyCount(Count count) {
        if (count == null) {
            showPlaceholder();
            return;
        }
        if (shown == null) {
            amount.setText(count.text());
        } else {
            amount.getElement().executeJs(COUNT_UP, (double) shown, (double) count.value(), count.text());
            showChange(count.value() - shown);
        }
        shown = count.value();
    }

    private void applyText(Text text) {
        if (text == null) {
            showPlaceholder();
            return;
        }
        amount.setText(text.text());
        amount.setClassName(VALUE_CLASS + " stat-tone-" + text.tone());
        change.setVisible(false);
    }

    /// Nothing has loaded yet: the placeholder, no tone, no change line.
    private void showPlaceholder() {
        amount.setText(UiFormat.NOT_AVAILABLE);
        amount.setClassName(VALUE_CLASS);
        change.setVisible(false);
        shown = null;
    }

    /// A change arrow sized to the change text, not to the icon's default box.
    private static Icon arrow(VaadinIcon kind) {
        var icon = kind.create();
        icon.addClassName("stat-change-icon");
        return icon;
    }

    private void showChange(long difference) {
        change.setVisible(true);
        change.removeAll();
        if (difference > 0) {
            change.setClassName("stat-change stat-change-up");
            change.add(
                    arrow(VaadinIcon.ARROW_UP),
                    new Span(getTranslation("overview.delta.up", UiFormat.count(difference))));
        } else if (difference < 0) {
            change.setClassName("stat-change stat-change-down");
            change.add(
                    arrow(VaadinIcon.ARROW_DOWN),
                    new Span(getTranslation("overview.delta.down", UiFormat.count(-difference))));
        } else {
            change.setClassName("stat-change stat-change-none");
            change.add(new Span(getTranslation("overview.delta.none")));
        }
    }
}
