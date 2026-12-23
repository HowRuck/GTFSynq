package org.example.gtfsynq.ui.support;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.PollEvent;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.html.Div;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The view-side half of a poll interval: it is set while the view is attached, cleared when it goes
/// away, and the task runs once per poll in between.
///
/// The UI is the thing that polls, so a view that only registers a listener and forgets the interval
/// leaves a browser waking a server for a page nobody is looking at. That is what these assert.
class PollingTest {

    private static final int INTERVAL = 60_000;

    @Test
    void anAttachedOwnerPollsAtItsIntervalAndRunsTheTaskOnce() {
        try (var test = new TestUi()) {
            var runs = new ArrayList<UI>();
            var panel = new Div();
            Polling.whileAttached(panel, INTERVAL, runs::add);

            test.show(panel);

            assertThat(test.ui().getPollInterval())
                    .as("the UI carries the interval, not the view")
                    .isEqualTo(INTERVAL);
            assertThat(runs)
                    .as("the first load happens on attach, without waiting for a poll")
                    .isEqualTo(List.of(test.ui()));
        }
    }

    @Test
    void eachPollRunsThePollTask() {
        try (var test = new TestUi()) {
            var attaches = new ArrayList<UI>();
            var polls = new ArrayList<UI>();
            var panel = new Div();
            Polling.whileAttached(panel, INTERVAL, attaches::add, polls::add);
            test.show(panel);

            poll(test.ui());
            poll(test.ui());

            assertThat(attaches.size()).as("a poll is not an attach").isEqualTo(1);
            assertThat(polls.size()).as("one run per tick").isEqualTo(2);
        }
    }

    @Test
    void aDetachedOwnerStopsTheUiFromPolling() {
        try (var test = new TestUi()) {
            var runs = new ArrayList<UI>();
            var panel = new Div();
            Polling.whileAttached(panel, INTERVAL, runs::add);
            test.show(panel);

            detach(test.ui(), panel);

            assertThat(test.ui().getPollInterval())
                    .as("a view that is gone must not keep the browser polling")
                    .isEqualTo(-1);
            poll(test.ui());
            assertThat(runs.size()).as("the listener went with the view").isEqualTo(1);
        }
    }

    @Test
    void reattachingStartsAPollCycleAgain() {
        try (var test = new TestUi()) {
            var runs = new ArrayList<UI>();
            var panel = new Div();
            Polling.whileAttached(panel, INTERVAL, runs::add);

            test.show(panel);
            detach(test.ui(), panel);
            test.show(panel);

            assertThat(test.ui().getPollInterval()).isEqualTo(INTERVAL);
            assertThat(runs.size()).as("each attach loads once").isEqualTo(2);
            poll(test.ui());
            assertThat(runs.size()).as("the second cycle polls like the first").isEqualTo(3);
        }
    }

    /// Delivers a poll the way the browser's timer does.
    private static void poll(UI ui) {
        com.vaadin.flow.component.ComponentUtil.fireEvent(ui, new PollEvent(ui, true));
    }

    private static void detach(UI ui, Component component) {
        ui.remove(component);
    }
}
