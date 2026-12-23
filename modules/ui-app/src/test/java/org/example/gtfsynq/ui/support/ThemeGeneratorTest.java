package org.example.gtfsynq.ui.support;

import static org.assertj.core.api.Assertions.*;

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

        assertThat(theme.accentLight()).isEqualTo(ACCENT);
        assertThat(theme.backgroundLight()).isEqualTo(LIGHT_BACKGROUND);
        assertThat(theme.backgroundDark()).isEqualTo(DARK_BACKGROUND);
        assertThat(theme.checks().stream().allMatch(ContrastCheck::passes)).isTrue();
        var accentLight = check(theme, "accent-light");
        assertThat(accentLight.ratio()).isCloseTo(accentLight.inputRatio(), within(1e-9));
    }

    @Test
    void theDarkAccentIsLightenedUntilItPasses() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertThat(theme.accentDark()).isNotEqualTo(ACCENT);
        var check = check(theme, "accent-dark");
        assertThat(check.inputRatio() < WcagContrast.AA_NORMAL_TEXT).isTrue();
        assertThat(check.passes()).isTrue();
        assertThat(check.ratio() >= WcagContrast.AA_NORMAL_TEXT).isTrue();
        // Hue and chroma are kept: the adjusted accent is still the same blue family.
        var adjusted = HexColor.of(theme.accentDark()).toRgbColor();
        var input = HexColor.of(ACCENT).toRgbColor();
        assertThat(adjusted.b() > adjusted.r()).as("still blue-dominant").isTrue();
        assertThat(WcagContrast.relativeLuminance(adjusted) > WcagContrast.relativeLuminance(input))
                .isTrue();
    }

    @Test
    void aMidGrayAccentIsDarkenedOnALightBackground() {
        var theme = ThemeGenerator.generate("#808080", "#ffffff", DARK_BACKGROUND, Options.PLAIN);

        var check = check(theme, "accent-light");
        assertThat(check.inputRatio() < WcagContrast.AA_NORMAL_TEXT).isTrue();
        assertThat(check.passes()).isTrue();
        var adjusted = HexColor.of(theme.accentLight()).toRgbColor();
        assertThat(WcagContrast.relativeLuminance(adjusted)
                        < WcagContrast.relativeLuminance(new RgbColor(0x80, 0x80, 0x80)))
                .isTrue();
    }

    @Test
    void aBackgroundThatCannotCarryItsTextColorIsMovedTowardItsScheme() {
        // #606060 as the "light" background fails black text (3.34:1), so it is lightened.
        var theme = ThemeGenerator.generate(ACCENT, "#606060", DARK_BACKGROUND, Options.PLAIN);

        assertThat(theme.backgroundLight()).isNotEqualTo("#606060");
        assertThat(check(theme, "text-light").passes()).isTrue();
        // ...and the accent is then re-checked against the adjusted background.
        assertThat(check(theme, "accent-light").passes()).isTrue();
    }

    @Test
    void textOnAccentPassesWithBlackOrWhiteInBothSchemes() {
        var theme = ThemeGenerator.generate("#808080", "#ffffff", DARK_BACKGROUND, Options.PLAIN);

        assertThat(check(theme, "on-accent-light").passes()).isTrue();
        assertThat(check(theme, "on-accent-dark").passes()).isTrue();
    }

    @Test
    void everyReportRowCarriesItsInputPair() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertThat(theme.checks().size()).isEqualTo(6);
        for (var check : theme.checks()) {
            assertThat(check.required() == WcagContrast.AA_NORMAL_TEXT).isTrue();
            assertThat(check.inputRatio() > 0).isTrue();
        }
    }

    @Test
    void theCssCarriesTheFourTokensAndTheColorScheme() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);

        assertThat(theme.css().contains("color-scheme: light dark;")).isTrue();
        assertThat(theme.css().contains("--aura-accent-color-light: " + theme.accentLight() + ";"))
                .isTrue();
        assertThat(theme.css().contains("--aura-accent-color-dark: " + theme.accentDark() + ";"))
                .isTrue();
        assertThat(theme.css().contains("--aura-background-color-light: " + theme.backgroundLight() + ";"))
                .isTrue();
        assertThat(theme.css().contains("--aura-background-color-dark: " + theme.backgroundDark() + ";"))
                .isTrue();
    }

    @Test
    void anUnparseableColorIsRejected() {
        assertThatThrownBy(
                        () -> ThemeGenerator.generate("not-a-color", LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTranslucentColorIsRejected() {
        assertThatThrownBy(() -> ThemeGenerator.generate("#4d699b80", LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN))
                .isInstanceOf(IllegalArgumentException.class);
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
        assertThat(withGradient.gradientLight()).isNotNull();
        assertThat(withGradient.gradientDark()).isNotNull();
        assertThat(withGradient.css().contains("body::before")).isTrue();
        assertThat(withGradient
                        .css()
                        .contains("light-dark(" + withGradient.gradientLight() + ", " + withGradient.gradientDark()
                                + ")"))
                .isTrue();

        var without = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);
        assertThat(without.gradientLight()).isNull();
        assertThat(without.gradientDark()).isNull();
        assertThat(without.css().contains("body::before")).isFalse();
    }

    @Test
    void theGradientSurvivesExtremeBackgrounds() {
        // Pure white and pure black leave no luminance room for a tint; the solve falls back to
        // less chroma and still returns a safe color.
        var theme = ThemeGenerator.generate(ACCENT, "#ffffff", "#000000", new Options(true, false));
        assertThat(theme.gradientLight()).isNotNull();
        assertThat(theme.gradientDark()).isNotNull();
        assertThat(theme.checks().stream().allMatch(ContrastCheck::passes)).isTrue();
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
        assertThat(WcagContrast.contrastRatio(accent, tint) >= WcagContrast.contrastRatio(accent, background) - 1e-9)
                .as("accent vs tint must not be worse than accent vs background")
                .isTrue();
        assertThat(WcagContrast.contrastRatio(text, tint) >= WcagContrast.contrastRatio(text, background) - 1e-9)
                .as("text vs tint must not be worse than text vs background")
                .isTrue();
        assertThat(WcagContrast.relativeLuminance(tint))
                .as("the tint keeps the background's luminance")
                .isCloseTo(WcagContrast.relativeLuminance(background), within(0.01));
    }

    @Test
    void themedBackgroundsCarryTheAccentHueAtThePickedLuminance() {
        // The Kanso backgrounds already pass, so theming only re-hues them: same luminance, accent hue.
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, new Options(false, true));

        assertThat(theme.backgroundLight()).isNotEqualTo(LIGHT_BACKGROUND);
        assertThat(theme.backgroundDark()).isNotEqualTo(DARK_BACKGROUND);
        assertThat(WcagContrast.relativeLuminance(
                        HexColor.of(theme.backgroundLight()).toRgbColor()))
                .as("the themed light background keeps the picked luminance")
                .isCloseTo(
                        WcagContrast.relativeLuminance(
                                HexColor.of(LIGHT_BACKGROUND).toRgbColor()),
                        within(0.01));
        assertThat(WcagContrast.relativeLuminance(
                        HexColor.of(theme.backgroundDark()).toRgbColor()))
                .as("the themed dark background keeps the picked luminance")
                .isCloseTo(
                        WcagContrast.relativeLuminance(
                                HexColor.of(DARK_BACKGROUND).toRgbColor()),
                        within(0.01));
        assertHueClose(theme.backgroundLight(), ACCENT);
        assertHueClose(theme.backgroundDark(), ACCENT);
        assertThat(theme.checks().stream().allMatch(ContrastCheck::passes)).isTrue();
    }

    @Test
    void plainBackgroundsKeepThePickedColors() {
        var theme = ThemeGenerator.generate(ACCENT, LIGHT_BACKGROUND, DARK_BACKGROUND, Options.PLAIN);
        assertThat(theme.backgroundLight()).isEqualTo(LIGHT_BACKGROUND);
        assertThat(theme.backgroundDark()).isEqualTo(DARK_BACKGROUND);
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
        assertThat(Math.min(difference, 360 - difference) < 10)
                .as("hue " + backgroundHue + " vs " + accentHue)
                .isTrue();
    }

    @Test
    void aScreamingAccentIsTonedDownToTheChromaCap() {
        // Pure sRGB red measures about 0.26 OKLCH chroma; the cap tones it to a muted red. The
        // muted Kanso blue (about 0.08) passing through unchanged is covered by
        // compliantInputPassesThroughUnchanged.
        var theme = ThemeGenerator.generate("#ff0000", "#ffffff", "#000000", Options.PLAIN);
        assertChromaCapped(theme.accentLight());
        assertChromaCapped(theme.accentDark());
        assertThat(theme.checks().stream().allMatch(ContrastCheck::passes)).isTrue();
    }

    private static void assertChromaCapped(String hex) {
        var chroma =
                SrgbOklab.toOklab(HexColor.of(hex).toRgbColor()).toOklchColor().c();
        assertThat(chroma <= 0.11)
                .as("chroma " + chroma + " of " + hex + " exceeds the Kanso-muted cap")
                .isTrue();
    }
}
