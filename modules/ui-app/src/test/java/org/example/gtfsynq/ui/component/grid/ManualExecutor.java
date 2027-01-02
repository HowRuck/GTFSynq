package org.example.gtfsynq.ui.component.grid;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executor;

/// An executor that holds tasks until the test runs them, so a load's timing is deterministic.
final class ManualExecutor implements Executor {

    private static final int MAX_ROUNDS = 100;

    private final Deque<Runnable> tasks = new ArrayDeque<>();

    @Override
    public void execute(Runnable command) {
        tasks.add(command);
    }

    int pending() {
        return tasks.size();
    }

    /// Runs every pending task, including the ones they schedule, up to a cap that fails a test
    /// whose loads keep scheduling each other.
    void runAll() {
        for (var round = 0; !tasks.isEmpty() && round < MAX_ROUNDS; round++) {
            tasks.remove().run();
        }
        if (!tasks.isEmpty()) {
            throw new IllegalStateException("tasks keep scheduling each other");
        }
    }
}
