package org.example.gtfsynq.ui.support;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.function.DeploymentConfiguration;
import com.vaadin.flow.server.Command;
import com.vaadin.flow.server.VaadinSession;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/// A UI that behaves like a request: it is current on the calling thread and holds the lock of the
/// session it belongs to.
///
/// That is the condition a signal binding needs before it is live. An effect owned by a component
/// runs while the component is attached and its UI is current and locked; a component attached to a
/// bare `new UI()` has neither a session nor a lock, so its effects stay inactive and a signal write
/// is queued into `UI.access` where nothing ever runs it.
///
/// A `UI.access` task runs as soon as it is submitted, instead of being queued until the lock is
/// released, so a test can assert what an off-thread reply pushed to the UI.
///
/// Use it around a test block that attaches components and writes signals:
///
/// ```java
/// try (var ui = new TestUi()) {
///     var card = ui.show(new StatCard("Live trips"));
///     ...
/// }
/// ```
public final class TestUi implements AutoCloseable {

    private final Session session = new Session();

    private final UI ui = new UI();

    public TestUi() {
        session.lock();
        ui.getInternals().setSession(session);
        UI.setCurrent(ui);
    }

    /// Attaches the component to this UI, the way adding it to a layout in a view does.
    public <T extends Component> T show(T component) {
        ui.add(component);
        return component;
    }

    /// The UI this fixture drives, current on the calling thread.
    public UI ui() {
        return ui;
    }

    @Override
    public void close() {
        // Detach first, which disables the bindings of everything in the UI.
        ui.getInternals().setSession(null);
        UI.setCurrent(null);
        session.unlock();
    }

    /// A session with a lock this thread can hold, without a servlet environment behind it.
    ///
    /// No configuration is reported, which keeps a component attach from doing development-mode
    /// bookkeeping that would look for a service.
    private static final class Session extends VaadinSession {

        private final ReentrantLock lock = new ReentrantLock();

        private Session() {
            super(null);
        }

        @Override
        public Lock getLockInstance() {
            return lock;
        }

        @Override
        public void lock() {
            lock.lock();
        }

        @Override
        public void unlock() {
            lock.unlock();
        }

        @Override
        public DeploymentConfiguration getConfiguration() {
            return null;
        }

        /// Runs an access task immediately, the way a request ends with its queued tasks run.
        ///
        /// A real session hands the task to `VaadinService.accessSession`, which queues it and
        /// purges the queue when the lock is released — and a test holds the lock for its whole
        /// block, so a queued task would never run before the assertions. Running it here keeps the
        /// ordering the fixture promises: a write reaches the UI before the test looks at it.
        @Override
        public Future<Void> access(Command command) {
            command.execute();
            return CompletableFuture.completedFuture(null);
        }
    }
}
