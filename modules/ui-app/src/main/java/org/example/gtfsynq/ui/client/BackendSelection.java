package org.example.gtfsynq.ui.client;

import com.vaadin.flow.server.VaadinSession;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jspecify.annotations.Nullable;

/// The query backend the console asks api-app to use (A/B test, docs/clickhouse-evaluation.md).
///
/// The choice lives on the Vaadin session, so two browser sessions can compare backends side by
/// side. {@link #current()} is session-aware but never requires one: grid loads and background
/// refreshes run on virtual threads where {@link VaadinSession#getCurrent()} is null, and those
/// calls fall back to the configured default ({@code gtfsynq.ui.backend}).
@ApplicationScoped
public class BackendSelection {

    /// Session attribute key holding the selected backend id ("postgres" or "clickhouse").
    public static final String SESSION_ATTRIBUTE = "gtfsynq.backend";

    private final String defaultBackend;

    @Inject
    public BackendSelection(
            @ConfigProperty(name = "gtfsynq.ui.backend", defaultValue = "postgres") String defaultBackend) {
        this.defaultBackend = defaultBackend;
    }

    /// The backend id to send with every api-app call: the session's choice, else the default.
    public String current() {
        var session = VaadinSession.getCurrent();
        if (session != null) {
            var selected = session.getAttribute(SESSION_ATTRIBUTE);
            if (selected instanceof String value && !value.isBlank()) {
                return value;
            }
        }
        return defaultBackend;
    }

    /// Stores the choice on the current session. No-op without a session.
    public void select(String backend) {
        var session = VaadinSession.getCurrent();
        if (session != null) {
            session.setAttribute(SESSION_ATTRIBUTE, backend);
        }
    }

    /// The session's explicit choice, or null when the session follows the configured default.
    public @Nullable String selected() {
        var session = VaadinSession.getCurrent();
        if (session == null) {
            return null;
        }
        var selected = session.getAttribute(SESSION_ATTRIBUTE);
        return selected instanceof String value ? value : null;
    }
}
