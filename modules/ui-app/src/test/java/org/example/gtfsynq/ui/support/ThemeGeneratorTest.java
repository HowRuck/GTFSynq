package org.example.gtfsynq.ui.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import in.virit.color.HexColor;
import in.virit.color.RgbColor;
import org.example.gtfsynq.ui.support.ThemeGenerator.ContrastCheck;
import org.example.gtfsynq.ui.support.ThemeGenerator.GeneratedTheme;
import org.example.gtfsynq.ui.support.ThemeGenerator.Options;
import org.junit.jupiter.api.Test;

/// The theme generator: compliant input passes through untouched, failing input is adjusted in
/// OKLCH lightness until every WCAG 2.2 AA pair passes, and the report says what changed.
class ThemeGeneratorTest {

    /// The console's own Kanso palette: the accent passes on pearl (4.88:1) but not on ink (3.26:1),
    /// which is why the dark scheme carries a lighter blue.
    private static final String ACCENT = "#4d699b";

    private static final String LIGHT_BACKGROUND = "#f2f1ef";

    private static final String DARK_BACKGROUND = "#14171d";

    @Test
    void compliantInputPassesThroughUnchanged() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertEquals(ACCENT, theme.accentLight());
        assertEquals(LIGHT_BACKGROUND, theme.backgroundLight());
        assertEquals(DARK_BACKGROUND, theme.backgroundDark());
        assertTrue(theme.checks().stream().allMatch(ContrastCheck::passes));
        var accentLight = check(theme, "accent-light");
        assertEquals(accentLight.inputRatio(), accentLight.ratio(), 1e-9);
    }

    @Test
    void theDarkAccentIsLightenedUntilItPasses() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertNotEquals(ACCENT, theme.accentDark());
        var check = check(theme, "accent-dark");
        assertTrue(check.inputRatio() < WcagContrast.AA_NORMAL_TEXT);
        assertTrue(check.passes());
        assertTrue(check.ratio() >= WcagContrast.AA_NORMAL_TEXT);
        // Hue and chroma are kept: the adjusted accent is still the same blue family.
        var adjusted = HexColor.of(theme.accentDark()).toRgbColor();
        var input = HexColor.of(ACCENT).toRgbColor();
        assertTrue(adjusted.b() > adjusted.r(), "still blue-dominant");
        assertTrue(WcagContrast.relativeLuminance(adjusted) > WcagContrast.relativeLuminance(input));
    }

    @Test
    void aMidGrayAccentIsDarkenedOnALightBackground() {
        var theme = ThemeGenerator.generate("#808080", "#ffffff", DARK_BACKGROUND, Options.PLAIN);

        var check = check(theme, "accent-light");
        assertTrue(check.inputRatio() < WcagContrast.AA_NORMAL_TEXT);
        assertTrue(check.passes());
        var adjusted = HexColor.of(theme.accentLight()).toRgbColor();
        assertTrue(WcagContrast.relativeLuminance(adjusted)
                < WcagContrast.relativeLuminance(new RgbColor(0x80, 0x80, 0x80)));
    }

    @Test
    void aBackgroundThatCannotCarryItsTextColorIsMovedTowardItsScheme() {
        // #606060 as the "light" background fails black text (3.34:1), so it is lightened.
        var theme = ThemeGenerator.generate(ACCENT, "#606060", DARK_BACKGROUND, Options.PLAIN);

        assertNotEquals("#606060", theme.backgroundLight());
        assertTrue(check(theme, "text-light").passes());
        // ...and the accent is then re-checked against the adjusted background.
        assertTrue(check(theme, "accent-light").passes());
    }

    @Test
    void textOnAccentPassesWithBlackOrWhiteInBothSchemes() {
        var theme = ThemeGenerator.generate("#808080", "#ffffff", DARK_BACKGROUND, Options.PLAIN);

        assertTrue(check(theme, "on-accent-light").passes());
        assertTrue(check(theme, "on-accent-dark").passes());
    }

    @Test
    void everyReportRowCarriesItsInputPair() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertEquals(6, theme.checks().size());
        for (var check : theme.checks()) {
            assertTrue(check.required() == WcagContrast.AA_NORMAL_TEXT);
            assertTrue(check.inputRatio() > 0);
        }
    }

    @Test
    void theCssCarriesTheFourTokensAndTheColorScheme() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertTrue(theme.css().contains("color-scheme: light dark;"));
        assertTrue(theme.css().contains("--aura-accent-color-light: " + theme.accentLight() + ";"));
        assertTrue(theme.css().contains("--aura-accent-color-dark: " + theme.accentDark() + ";"));
        assertTrue(theme.css().contains("--aura-background-color-light: " + theme.backgroundLight() + ";"));
        assertTrue(theme.css().contains("--aura-background-color-dark: " + theme.backgroundDark() + ";"));
    }

    @Test
    void anUnparseableColorIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ThemeGenerator.generate("not-a-color", LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN));
    }

    @Test
    void aTranslucentColorIsRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> ThemeGenerator.generate("#4d699b80", LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN));
    }

    private static ContrastCheck check(GeneratedTheme theme, String key) {
        return theme.checks().stream()
                .filter(check -> check.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no check named " + key));
    }

    @Test
    void theGradientTintNeverWeakensACheckedPair() {
        for (var inputs : new String[][] {
            {ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND},
            {"#808080", "#ffffff", DARK_BACKGROUND},
            {ACCENT, "#606060", DARK_BACKGROUND},
            {"#cc6d00", LIGHT_BACKGROUND, DARK_BACKGROUND},
        }) {
            var theme = ThemeGenerator.generate(inputs[0], inputs[1], inputs[2], new Options(true, false));
            assertGradientSafe(theme, true);
            assertGradientSafe(theme, false);
        }
    }

    @Test
    void theGradientCssAppearsOnlyWhenEnabled() {
        var withGradient = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, new Options(true, false));
        assertNotNull(withGradient.gradientLight());
        assertNotNull(withGradient.gradientDark());
        assertTrue(withGradient.css().contains("body::before"));
        assertTrue(withGradient
                .css()
                .contains("light-dark(" + withGradient.gradientLight() + ", " + withGradient.gradientDark() + ")"));

        var without = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);
        assertNull(without.gradientLight());
        assertNull(without.gradientDark());
        assertFalse(without.css().contains("body::before"));
    }

    @Test
    void theGradientSurvivesExtremeBackgrounds() {
        // Pure white and pure black leave no luminance room for a tint; the solve falls back to
        // less chroma and still returns a safe color.
        var theme = ThemeGenerator.generate(ACCENT, "#ffffff", "#000000", new Options(true, false));
        assertNotNull(theme.gradientLight());
        assertNotNull(theme.gradientDark());
        assertTrue(theme.checks().stream().allMatch(ContrastCheck::passes));
        assertGradientSafe(theme, true);
        assertGradientSafe(theme, false);
    }

    /// The gradient end must not be worse than the solid background for any checked probe: the same
    /// or a higher luminance in the light scheme, the same or a lower one in the dark scheme, and
    /// near the background's luminance either way.
    private static void assertGradientSafe(GeneratedTheme theme, boolean light) {
        var background = HexColor.of(light ? theme.backgroundLight() : theme.backgroundDark())
                .toRgbColor();
        var accent =
                HexColor.of(light ? theme.accentLight() : theme.accentDark()).toRgbColor();
        var tint = HexColor.of(light ? theme.gradientLight() : theme.gradientDark())
                .toRgbColor();
        var text = light ? WcagContrast.BLACK : WcagContrast.WHITE;
        assertTrue(
                WcagContrast.contrastRatio(accent, tint) >= WcagContrast.contrastRatio(accent, background) - 1e-9,
                "accent vs tint must not be worse than accent vs background");
        assertTrue(
                WcagContrast.contrastRatio(text, tint) >= WcagContrast.contrastRatio(text, background) - 1e-9,
                "text vs tint must not be worse than text vs background");
        assertEquals(
                WcagContrast.relativeLuminance(background),
                WcagContrast.relativeLuminance(tint),
                0.01,
                "the tint keeps the background's luminance");
    }

    @Test
    void themedBackgroundsCarryTheAccentHueAtThePickedLuminance() {
        // The Kanso backgrounds already pass, so theming only re-hues them: same luminance, accent hue.
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, new Options(false, true));

        assertNotEquals(LIGHT_BACKGROUND, theme.backgroundLight());
        assertNotEquals(DARK_BACKGROUND, theme.backgroundDark());
        assertEquals(
                WcagContrast.relativeLuminance(HexColor.of(LIGHT_BACKGROUND).toRgbColor()),
                WcagContrast.relativeLuminance(
                        HexColor.of(theme.backgroundLight()).toRgbColor()),
                0.01,
                "the themed light background keeps the picked luminance");
        assertEquals(
                WcagContrast.relativeLuminance(HexColor.of(DARK_BACKGROUND).toRgbColor()),
                WcagContrast.relativeLuminance(
                        HexColor.of(theme.backgroundDark()).toRgbColor()),
                0.01,
                "the themed dark background keeps the picked luminance");
        assertHueClose(theme.backgroundLight(), ACCENT);
        assertHueClose(theme.backgroundDark(), ACCENT);
        assertTrue(theme.checks().stream().allMatch(ContrastCheck::passes));
    }

    @Test
    void plainBackgroundsKeepThePickedColors() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);
        assertEquals(LIGHT_BACKGROUND, theme.backgroundLight());
        assertEquals(DARK_BACKGROUND, theme.backgroundDark());
    }

    /// The themed background's OKLCH hue sits near the accent's (circular difference).
    private static void assertHueClose(String backgroundHex, String accentHex) {
        var backgroundHue = SrgbOklab.toOklab(HexColor.of(backgroundHex).toRgbColor())
                .toOklchColor()
                .h();
        var accentHue = SrgbOklab.toOklab(HexColor.of(accentHex).toRgbColor())
                .toOklchColor()
                .h();
        var difference = Math.abs(backgroundHue - accentHue) % 360;
        assertTrue(Math.min(difference, 360 - difference) < 10, "hue " + backgroundHue + " vs " + accentHue);
    }

    @Test
    void aScreamingAccentIsTonedDownToTheChromaCap() {
        // Pure sRGB red measures about 0.26 OKLCH chroma; the cap tones it to a muted red. The
        // muted Kanso blue (about 0.08) passing through unchanged is covered by
        // compliantInputPassesThroughUnchanged.
        var theme = ThemeGenerator.generate("#ff0000", "#ffffff", "#000000", Options.PLAIN);
        assertChromaCapped(theme.accentLight());
        assertChromaCapped(theme.accentDark());
        assertTrue(theme.checks().stream().allMatch(ContrastCheck::passes));
    }

    private static void assertChromaCapped(String hex) {
        var chroma =
                SrgbOklab.toOklab(HexColor.of(hex).toRgbColor()).toOklchColor().c();
        assertTrue(chroma <= 0.11, "chroma " + chroma + " of " + hex + " exceeds the Kanso-muted cap");
    }
}
