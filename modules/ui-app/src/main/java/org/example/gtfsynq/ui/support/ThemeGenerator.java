package org.example.gtfsynq.ui.support;

import in.virit.color.Color;
import in.virit.color.OklchColor;
import in.virit.color.RgbColor;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Generates a WCAG 2.2 AA-checked Aura theme from three colors: an accent, a light background and
/// a dark background.
///
/// The generated CSS sets only the four tokens the inputs map to — {@code --aura-accent-color-light},
/// {@code --aura-accent-color-dark}, {@code --aura-background-color-light} and
/// {@code --aura-background-color-dark} — because Aura derives text, border, surface and overlay
/// colors from them. What the generator guarantees is the contrast of the pairs those tokens
/// directly determine, each against SC 1.4.3 at 4.5:1 (which also covers large text at 3:1 and
/// SC 1.4.11 non-text contrast at 3:1):
///
/// - the accent against its background, in both schemes (accent text, links, focus rings),
/// - text on the accent (primary button labels), probed with the better of black and white,
/// - body text on each background, probed with the extreme text colors black on the light
///   background and white on the dark one: Aura derives its neutral text from the background, and
///   a background that cannot carry even the extreme text color cannot carry the derived one.
///
/// One accent input yields two variants, because a color that reads well on a light background
/// usually fails on a dark one (the Kanso blue measures 4.88:1 on pearl but 3.26:1 on ink). A color
/// that fails is adjusted in OKLCH — lightness moved toward its scheme's extreme, hue kept, chroma
/// faded toward that extreme — by the smallest step that makes every pair pass, and each report row
/// carries both the input and the adjusted ratio.
///
/// With the gradient enabled, the CSS also carries a slight accent-tinted gradient over the app
/// background. With themed backgrounds enabled, the picked backgrounds are re-hued toward the
/// accent. Both tints are solved to the background's exact luminance — contrast ratios depend only
/// on luminance — and nudged to the contrast-safe side after 8-bit quantization, so every checked
/// ratio holds across the tint unchanged. An accent louder than {@link #MAX_ACCENT_CHROMA} OKLCH
/// chroma is toned down first, so a neon pick cannot scream through the generated theme.
public final class ThemeGenerator {

    /// Binary search steps per adjustment; 24 steps resolve OKLCH lightness to about 0.00006.
    private static final int SEARCH_STEPS = 24;

    /// Most OKLCH chroma an accent may keep, held at the console's muted Kanso range so a generated
    /// theme always keeps the material style: ink-washed and low-chroma. Pure sRGB red measures
    /// about 0.26, Aura's stock blue 0.2, the Kanso accent blue 0.08 — louder picks are toned down
    /// to this cap, hue and lightness kept.
    private static final double MAX_ACCENT_CHROMA = 0.10;

    private ThemeGenerator() {}

    /// One contrast pair of the generated theme, with the input pair it was adjusted from.
    ///
    /// @param key stable identifier the view translates ({@code theme.check.<key>})
    /// @param foreground final foreground color, lowercase hex
    /// @param background final background color, lowercase hex
    /// @param ratio contrast ratio of the final pair
    /// @param required the WCAG threshold applied to the final pair
    /// @param passes whether the final pair meets {@code required}
    /// @param inputForeground the foreground as entered, lowercase hex
    /// @param inputBackground the background as entered, lowercase hex
    /// @param inputRatio contrast ratio of the input pair
    public record ContrastCheck(
            String key,
            String foreground,
            String background,
            double ratio,
            double required,
            boolean passes,
            String inputForeground,
            String inputBackground,
            double inputRatio) {}

    /// What the generator derives beyond the four tokens.
    ///
    /// @param gradient the slight accent-tinted gradient over the app background
    /// @param themedBackgrounds re-hue the picked backgrounds toward the accent, luminance kept
    public record Options(boolean gradient, boolean themedBackgrounds) {

        /// Both derivations off: the picked colors pass through, adjusted only for contrast.
        public static final Options PLAIN = new Options(false, false);

        /// Both derivations on, the picker's default.
        public static final Options DEFAULT = new Options(true, true);
    }

    /// The generated theme: the four token values, the gradient tints (null when the gradient is
    /// disabled), the contrast report and the CSS to paste into {@code aura-theme.css} and
    /// {@code styles.css}.
    public record GeneratedTheme(
            String accentLight,
            String accentDark,
            String backgroundLight,
            String backgroundDark,
            @Nullable String gradientLight,
            @Nullable String gradientDark,
            List<ContrastCheck> checks,
            String css) {}

    /// Generates the theme. Throws {@link IllegalArgumentException} when any input is not a
    /// parseable, opaque CSS color; callers validate with {@link Color#tryParseCssColor(String)}
    /// first so the field that is wrong can be marked.
    public static GeneratedTheme generate(
            String accent, String lightBackground, String darkBackground, Options options) {
        var inputAccent = tuneChroma(parse(accent, "accent"));
        var inputLight = parse(lightBackground, "light background");
        var inputDark = parse(darkBackground, "dark background");

        var backgroundLight = adjustBackground(inputLight, true);
        var backgroundDark = adjustBackground(inputDark, false);
        if (options.themedBackgrounds()) {
            // Re-hue toward the accent at the background's own luminance, so the checks below
            // measure exactly what ships. The safe-side nudge only ever moves the background away
            // from its text probe, so the background checks stay valid too.
            backgroundLight = accentTint(backgroundLight, inputAccent, true);
            backgroundDark = accentTint(backgroundDark, inputAccent, false);
        }
        var accentLight = adjustAccent(inputAccent, backgroundLight, true);
        var accentDark = adjustAccent(inputAccent, backgroundDark, false);

        var checks = new ArrayList<ContrastCheck>();
        checks.add(check("accent-light", accentLight, backgroundLight, inputAccent, inputLight));
        checks.add(check("accent-dark", accentDark, backgroundDark, inputAccent, inputDark));
        checks.add(textOnAccent("on-accent-light", accentLight, inputAccent));
        checks.add(textOnAccent("on-accent-dark", accentDark, inputAccent));
        checks.add(check("text-light", WcagContrast.BLACK, backgroundLight, WcagContrast.BLACK, inputLight));
        checks.add(check("text-dark", WcagContrast.WHITE, backgroundDark, WcagContrast.WHITE, inputDark));

        var hexAccentLight = hex(accentLight);
        var hexAccentDark = hex(accentDark);
        var hexBackgroundLight = hex(backgroundLight);
        var hexBackgroundDark = hex(backgroundDark);
        var gradientLight = options.gradient() ? hex(accentTint(backgroundLight, accentLight, true)) : null;
        var gradientDark = options.gradient() ? hex(accentTint(backgroundDark, accentDark, false)) : null;
        return new GeneratedTheme(
                hexAccentLight,
                hexAccentDark,
                hexBackgroundLight,
                hexBackgroundDark,
                gradientLight,
                gradientDark,
                List.copyOf(checks),
                css(hexAccentLight, hexAccentDark, hexBackgroundLight, hexBackgroundDark, gradientLight, gradientDark));
    }

    /// Adjusts a background so its scheme's extreme text color reaches 4.5:1 on it: black on a light
    /// background, white on a dark one. Lightness moves toward the scheme's end of the range, where
    /// the extreme always passes (21:1), so the search is bounded.
    private static RgbColor adjustBackground(RgbColor input, boolean light) {
        var text = light ? WcagContrast.BLACK : WcagContrast.WHITE;
        if (WcagContrast.contrastRatio(text, input) >= WcagContrast.AA_NORMAL_TEXT) {
            return input;
        }
        var bound = light ? 1.0 : 0.0;
        return searchLightness(
                input, bound, candidate -> WcagContrast.contrastRatio(text, candidate) >= WcagContrast.AA_NORMAL_TEXT);
    }

    /// Adjusts an accent so it reaches 4.5:1 on its background and still carries readable text.
    /// Light schemes darken the accent, dark schemes lighten it; at the bound (black or white) both
    /// constraints hold whenever the background itself was adjusted, so the search is bounded.
    private static RgbColor adjustAccent(RgbColor input, RgbColor background, boolean light) {
        if (accentPasses(input, background)) {
            return input;
        }
        var bound = light ? 0.0 : 1.0;
        return searchLightness(input, bound, candidate -> accentPasses(candidate, background));
    }

    private static boolean accentPasses(RgbColor accent, RgbColor background) {
        return WcagContrast.contrastRatio(accent, background) >= WcagContrast.AA_NORMAL_TEXT
                && WcagContrast.contrastRatio(WcagContrast.readableTextColor(accent), accent)
                        >= WcagContrast.AA_NORMAL_TEXT;
    }

    /// Binary search on OKLCH lightness between the input and the bound (0 or 1) for the passing
    /// color nearest the input. Hue is kept and chroma fades linearly to zero at the bound, so the
    /// bound itself is pure black or white — the extreme that always passes once the background was
    /// adjusted — while the input's own lightness keeps its chroma. The caller guarantees the input
    /// fails, and the constraint is monotonic along the search direction. If the bound unexpectedly
    /// fails too, the bound color is returned and the report row shows the failure.
    private static RgbColor searchLightness(RgbColor input, double bound, Predicate<RgbColor> constraint) {
        var oklch = SrgbOklab.toOklab(input).toOklchColor();
        var start = oklch.l();
        if (start == bound) {
            return atLightness(oklch, start, bound, bound);
        }
        var fail = start;
        var pass = bound;
        for (var step = 0; step < SEARCH_STEPS; step++) {
            var mid = (fail + pass) / 2;
            if (constraint.test(atLightness(oklch, start, bound, mid))) {
                pass = mid;
            } else {
                fail = mid;
            }
        }
        return atLightness(oklch, start, bound, pass);
    }

    /// The color at the given OKLCH lightness, chroma faded toward the bound. {@code toRgbColor}
    /// clamps out-of-gamut results into sRGB, so every searched candidate is a renderable color.
    private static RgbColor atLightness(OklchColor oklch, double start, double bound, double lightness) {
        var chroma = oklch.c() * Math.abs(lightness - bound) / Math.abs(start - bound);
        return new OklchColor(lightness, chroma, oklch.h()).toRgbColor();
    }

    /// The "text on accent" row: the better of black and white on the final accent, and the same
    /// probe on the input accent.
    private static ContrastCheck textOnAccent(String key, RgbColor accent, RgbColor inputAccent) {
        return check(
                key,
                WcagContrast.readableTextColor(accent),
                accent,
                WcagContrast.readableTextColor(inputAccent),
                inputAccent);
    }

    private static ContrastCheck check(
            String key, RgbColor foreground, RgbColor background, RgbColor inputForeground, RgbColor inputBackground) {
        var ratio = WcagContrast.contrastRatio(foreground, background);
        return new ContrastCheck(
                key,
                hex(foreground),
                hex(background),
                ratio,
                WcagContrast.AA_NORMAL_TEXT,
                ratio >= WcagContrast.AA_NORMAL_TEXT,
                hex(inputForeground),
                hex(inputBackground),
                WcagContrast.contrastRatio(inputForeground, inputBackground));
    }

    private static RgbColor parse(String value, String role) {
        var rgb = Color.tryParseCssColor(value)
                .orElseThrow(() -> new IllegalArgumentException("Not a CSS color, " + role + ": " + value))
                .toRgbColor();
        if (rgb.a() < 1.0) {
            throw new IllegalArgumentException("Theme colors must be opaque, " + role + ": " + value);
        }
        return rgb;
    }

    /// Caps the accent's OKLCH chroma at {@link #MAX_ACCENT_CHROMA} so a neon pick is toned down to
    /// a muted theme color instead of screaming. Lightness and hue are kept; the contrast adjustment
    /// runs afterwards and measures the tuned color, so the checks still describe what ships.
    private static RgbColor tuneChroma(RgbColor color) {
        var oklch = SrgbOklab.toOklab(color).toOklchColor();
        if (oklch.c() <= MAX_ACCENT_CHROMA) {
            return color;
        }
        return new OklchColor(oklch.l(), MAX_ACCENT_CHROMA, oklch.h()).toRgbColor();
    }

    private static String hex(RgbColor color) {
        return "#%02x%02x%02x".formatted(color.r(), color.g(), color.b());
    }

    /// The accent tint for one scheme: the accent's hue at a fraction of its chroma, solved to the
    /// background's luminance. Used both for the gradient end and for themed backgrounds. Contrast
    /// ratios depend only on luminance, so a tint at the background's exact luminance leaves every
    /// checked ratio unchanged; the solve then nudges the quantized result to the safe side —
    /// lighter than the background in the light scheme, darker in the dark one — so the tint is
    /// never worse than the solid background for any probe. Chroma halves until the solve can reach
    /// the background's luminance (a pure white or black background leaves no room at full chroma);
    /// if even the achromatic solve cannot land on the safe side, the background itself is returned
    /// and the tint is invisible rather than unsafe.
    static RgbColor accentTint(RgbColor background, RgbColor accent, boolean light) {
        var target = WcagContrast.relativeLuminance(background);
        var accentOklch = SrgbOklab.toOklab(accent).toOklchColor();
        var chroma = Math.min(accentOklch.c() * 0.3, 0.05);
        for (var attempt = 0; attempt < 5; attempt++) {
            var tint = solveLuminance(target, chroma, accentOklch.h(), light);
            if (tint != null) {
                return tint;
            }
            chroma *= 0.5;
        }
        var achromatic = solveLuminance(target, 0.0, 0.0, light);
        return achromatic != null ? achromatic : background;
    }

    /// Solves OKLCH lightness for the target luminance at the given chroma and hue, then nudges the
    /// quantized color to the safe side. Returns null when the target is unreachable at this chroma
    /// or the nudge runs out of range, so the caller can retry with less chroma.
    private static @Nullable RgbColor solveLuminance(double target, double chroma, double hue, boolean light) {
        var lo = 0.0;
        var hi = 1.0;
        for (var step = 0; step < 40; step++) {
            var mid = (lo + hi) / 2;
            if (WcagContrast.relativeLuminance(new OklchColor(mid, chroma, hue).toRgbColor()) < target) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        var lightness = (lo + hi) / 2;
        var tint = new OklchColor(lightness, chroma, hue).toRgbColor();
        // 8-bit quantization can land a hair on the worse side; nudge in fine steps until it does
        // not. The step is a fraction of one 8-bit channel step in OKLCH lightness, so the overshoot
        // past the target luminance stays far below a percent.
        for (var nudge = 0; nudge < 512 && onWorseSide(tint, target, light); nudge++) {
            lightness += light ? 0.0005 : -0.0005;
            if (lightness < 0 || lightness > 1) {
                return null;
            }
            tint = new OklchColor(lightness, chroma, hue).toRgbColor();
        }
        return onWorseSide(tint, target, light) ? null : tint;
    }

    /// Whether the tint's luminance sits on the worse side of the background's: below it in the
    /// light scheme (dark foregrounds lose contrast), above it in the dark scheme (light ones do).
    private static boolean onWorseSide(RgbColor tint, double backgroundLuminance, boolean light) {
        var luminance = WcagContrast.relativeLuminance(tint);
        return light ? luminance < backgroundLuminance : luminance > backgroundLuminance;
    }

    private static String css(
            String accentLight,
            String accentDark,
            String backgroundLight,
            String backgroundDark,
            @Nullable String gradientLight,
            @Nullable String gradientDark) {
        var tokens = """
            /*
             * Generated by the GTFSynq theme picker. Every pair meets WCAG 2.2 SC 1.4.3 AA (4.5:1);
             * the console's contrast report lists the measured ratios. Paste this block into
             * modules/ui-app/src/main/resources/META-INF/resources/aura-theme.css.
             */
            html {
              color-scheme: light dark;
              --aura-accent-color-dark: %s;
              --aura-accent-color-light: %s;
              --aura-background-color-dark: %s;
              --aura-background-color-light: %s;
            }
            """.formatted(accentDark, accentLight, backgroundDark, backgroundLight);
        if (gradientLight == null || gradientDark == null) {
            return tokens;
        }
        return tokens + """
            /*
             * The slight accent gradient, into styles.css. It layers between the app background
             * and the content; the tint keeps the background's luminance, so every checked
             * contrast ratio holds across the gradient.
             */
            body::before {
              content: "";
              position: fixed;
              inset: 0;
              z-index: -1;
              pointer-events: none;
              background: linear-gradient(180deg, light-dark(%s, %s), transparent 70%%);
            }
            """.formatted(gradientLight, gradientDark);
    }
}
