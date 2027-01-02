package org.example.gtfsynq.ui.support;

import com.vaadin.flow.component.ComponentUtil;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.server.StreamRegistration;
import com.vaadin.flow.server.StreamResourceRegistry.ElementStreamResource;
import com.vaadin.flow.server.streams.DownloadDisposition;
import com.vaadin.flow.server.streams.DownloadHandler;
import com.vaadin.flow.server.streams.DownloadResponse;
import com.vaadin.flow.shared.Registration;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/// Applies a generated theme as a swappable stylesheet of the whole UI.
///
/// The theme picker generates its CSS as text, and
/// {@link com.vaadin.flow.component.page.Page#addStyleSheet(String)} loads a stylesheet from a
/// URL, so the CSS is served from a session-scoped resource and the page loads that resource's
/// URI. Each apply registers a fresh resource — its id is a random UUID, so every apply gets a
/// new URL and no browser cache can serve a stale theme — then removes the previous stylesheet
/// and unregisters its resource, so repeated applies replace instead of stacking and the session
/// registry does not leak. The resource is owned by the UI element, so the sheet survives
/// navigating between views, and serves the CSS inline as text/css, so the browser applies it as
/// a stylesheet rather than downloading it.
///
/// Runs on the UI thread with the session locked: registering a resource requires the session
/// lock, and the resource URI embeds the current UI's id.
public final class GeneratedThemeSheet {

    /// The registrations of the applied sheet, stored on the UI so a re-apply after navigating
    /// away and back still replaces rather than stacks.
    private record Applied(Registration sheet, StreamRegistration resource) {}

    private GeneratedThemeSheet() {}

    /// Applies {@code css} as the UI's generated-theme stylesheet, replacing any previous one.
    public static void apply(UI ui, String css) {
        StreamRegistration stream = ui.getSession().getResourceRegistry().registerResource(newResource(ui, css));

        var previous = ComponentUtil.getData(ui, Applied.class);
        if (previous != null) {
            previous.sheet().remove();
            previous.resource().unregister();
        }
        Registration sheet = ui.getPage().addStyleSheet(stream.getResourceUri().toString());
        ComponentUtil.setData(ui, Applied.class, new Applied(sheet, stream));
    }

    /// The session resource that serves {@code css} as an inline stylesheet owned by the UI
    /// element.
    static ElementStreamResource newResource(UI ui, String css) {
        byte[] bytes = css.getBytes(StandardCharsets.UTF_8);
        DownloadHandler handler = DownloadHandler.fromInputStream(_ -> newResponse(bytes), "generated-theme.css");
        return new ElementStreamResource(handler, ui.getElement(), DownloadDisposition.INLINE);
    }

    /// The response that serves the generated CSS: inline, as text/css, with its length known.
    static DownloadResponse newResponse(byte[] bytes) {
        return new DownloadResponse(new ByteArrayInputStream(bytes), "generated-theme.css", "text/css", bytes.length);
    }
}
