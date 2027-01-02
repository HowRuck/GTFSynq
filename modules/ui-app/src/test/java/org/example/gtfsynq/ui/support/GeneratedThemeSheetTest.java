package org.example.gtfsynq.ui.support;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.server.streams.DownloadDisposition;
import com.vaadin.flow.shared.ui.Dependency;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/// The generated theme is served from a session resource owned by the UI element and loaded
/// through the page's dynamic stylesheet API: each apply registers a fresh resource — a new URL,
/// so no browser cache can serve a stale theme — and removes the previous stylesheet, so applies
/// replace rather than stack.
class GeneratedThemeSheetTest {

    private static final String CSS = "html { --aura-accent-color-light: #123456; }";

    @Test
    void resourceServesTheCssInlineAsTextCss() throws Exception {
        try (var ui = new TestUi()) {
            var resource = GeneratedThemeSheet.newResource(ui.ui(), CSS);
            assertThat(resource.getDisposition()).isEqualTo(DownloadDisposition.INLINE);
            assertThat(resource.getName()).isEqualTo("generated-theme.css");

            var response = GeneratedThemeSheet.newResponse(CSS.getBytes(StandardCharsets.UTF_8));
            assertThat(response.getContentType()).isEqualTo("text/css");
            assertThat(response.getFileName()).isEqualTo("generated-theme.css");
            assertThat(response.getContentLength()).isEqualTo(CSS.getBytes(StandardCharsets.UTF_8).length);
            assertThat(response.getInputStream().readAllBytes()).isEqualTo(CSS.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void applyAddsAStylesheetDependencyPointingAtTheSessionResource() {
        try (var ui = new TestUi()) {
            GeneratedThemeSheet.apply(ui.ui(), CSS);

            assertThat(onlyStylesheet(ui).getUrl())
                    .startsWith("VAADIN/dynamic/resource/")
                    .endsWith("/generated-theme.css");
        }
    }

    @Test
    void reapplyReplacesThePreviousSheet() {
        try (var ui = new TestUi()) {
            GeneratedThemeSheet.apply(ui.ui(), CSS);
            var first = onlyStylesheet(ui);

            GeneratedThemeSheet.apply(ui.ui(), CSS + "\n");

            assertThat(onlyStylesheet(ui).getUrl())
                    .as("a fresh resource id gives every apply a new URL")
                    .isNotEqualTo(first.getUrl());
            assertThat(ui.ui().getInternals().getPendingStyleSheetRemovals())
                    .as("the previous stylesheet is removed")
                    .contains(first.getId());
        }
    }

    private static Dependency onlyStylesheet(TestUi ui) {
        var stylesheets = ui.ui().getInternals().getDependencyList().getPendingSendToClient().stream()
                .filter(dependency -> dependency.getType() == Dependency.Type.STYLESHEET)
                .toList();
        assertThat(stylesheets).hasSize(1);
        return stylesheets.get(0);
    }
}
