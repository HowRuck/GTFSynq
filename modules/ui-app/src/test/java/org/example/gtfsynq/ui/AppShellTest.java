package org.example.gtfsynq.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.vaadin.flow.server.PWA;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * Guards the PWA manifest the app shell declares.
 *
 * <p>The manifest is built from an annotation, so nothing verifies it at compile time: a mistyped
 * colour or an icon path that does not resolve degrades silently to a grey install prompt or to
 * Vaadin's placeholder logo. These checks fail the build instead.
 */
class AppShellTest {

    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final String STATIC_WEB_ROOT = "META-INF/resources/";

    private final PWA pwa = AppShell.class.getAnnotation(PWA.class);

    @Test
    void declaresManifestNameAndDescription() {
        assertNotNull(pwa, "AppShell must carry @PWA to serve the web application manifest");
        assertEquals("GTFSynq", pwa.name());
        assertFalse(pwa.description().isBlank(), "The manifest description is what an install prompt shows");
    }

    @Test
    void shortNameFitsTheHomeScreen() {
        // Flow silently truncates a longer value, so this has to be checked on the source value.
        assertEquals("GTFSynq", pwa.shortName());
        assertTrue(pwa.shortName().length() <= 12, "A home-screen label is limited to 12 characters");
    }

    @Test
    void colorsAreOpaqueHexValues() {
        // A manifest cannot read CSS custom properties: the values have to be literal colours.
        assertTrue(HEX_COLOR.matcher(pwa.themeColor()).matches(), pwa.themeColor());
        assertTrue(HEX_COLOR.matcher(pwa.backgroundColor()).matches(), pwa.backgroundColor());
    }

    @Test
    void iconExistsAtTheDeclaredPath() throws IOException {
        // Vaadin resizes this one image into every manifest, header and splash size, so a missing
        // or undersized file is the difference between the console's own mark and the Vaadin logo.
        String resource = STATIC_WEB_ROOT + pwa.iconPath();
        try (InputStream icon = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(icon, resource + " is missing from the static web resources");
            BufferedImage image = ImageIO.read(icon);
            assertNotNull(image, resource + " is not a readable PNG");
            assertEquals(image.getWidth(), image.getHeight(), "The icon is scaled to square sizes");
            assertTrue(image.getWidth() >= 512, "At least 512 px, as the docs require: " + image.getWidth());
        }
    }
}
