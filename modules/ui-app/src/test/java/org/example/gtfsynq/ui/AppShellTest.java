package org.example.gtfsynq.ui;

import static org.assertj.core.api.Assertions.*;

import com.vaadin.flow.component.page.Meta;
import com.vaadin.flow.server.PWA;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/// Guards the host-page declarations the app shell makes.
///
/// The manifest is built from an annotation, so nothing verifies it at compile time: a mistyped
/// colour or an icon path that does not resolve degrades silently to a grey install prompt or to
/// Vaadin's placeholder logo. These checks fail the build instead.
class AppShellTest {

    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final String STATIC_WEB_ROOT = "META-INF/resources/";

    private final PWA pwa = AppShell.class.getAnnotation(PWA.class);

    @Test
    void declaresManifestNameAndDescription() {
        assertThat(pwa)
                .as("AppShell must carry @PWA to serve the web application manifest")
                .isNotNull();
        assertThat(pwa.name()).isEqualTo("GTFSynq");
        assertThat(pwa.description().isBlank())
                .as("The manifest description is what an install prompt shows")
                .isFalse();
    }

    @Test
    void shortNameFitsTheHomeScreen() {
        // Flow silently truncates a longer value, so this has to be checked on the source value.
        assertThat(pwa.shortName()).isEqualTo("GTFSynq");
        assertThat(pwa.shortName().length() <= 12)
                .as("A home-screen label is limited to 12 characters")
                .isTrue();
    }

    @Test
    void colorsAreOpaqueHexValues() {
        // A manifest cannot read CSS custom properties: the values have to be literal colours.
        assertThat(HEX_COLOR.matcher(pwa.themeColor()).matches())
                .as(pwa.themeColor())
                .isTrue();
        assertThat(HEX_COLOR.matcher(pwa.backgroundColor()).matches())
                .as(pwa.backgroundColor())
                .isTrue();
    }

    @Test
    void declaresColorSchemeMetaForAndroidWebView() {
        var meta = AppShell.class.getAnnotation(Meta.class);
        assertThat(meta)
                .as("Android WebView needs a color-scheme meta tag to use the app's dark theme")
                .isNotNull();
        assertThat(meta.name()).isEqualTo("color-scheme");
        assertThat(meta.content()).isEqualTo("dark light");
    }

    @Test
    void iconExistsAtTheDeclaredPath() throws IOException {
        // Vaadin resizes this one image into every manifest, header and splash size, so a missing
        // or undersized file is the difference between the console's own mark and the Vaadin logo.
        var resource = STATIC_WEB_ROOT + pwa.iconPath();
        try (InputStream icon = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertThat(icon)
                    .as(resource + " is missing from the static web resources")
                    .isNotNull();
            var image = ImageIO.read(icon);
            assertThat(image).as(resource + " is not a readable PNG").isNotNull();
            assertThat(image.getHeight())
                    .as("The icon is scaled to square sizes")
                    .isEqualTo(image.getWidth());
            assertThat(image.getWidth() >= 512)
                    .as("At least 512 px, as the docs require: " + image.getWidth())
                    .isTrue();
        }
    }
}
