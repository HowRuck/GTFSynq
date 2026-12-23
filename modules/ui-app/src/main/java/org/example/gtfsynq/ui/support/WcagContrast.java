package org.example.gtfsynq.ui.support;

import in.virit.color.RgbColor;

/// WCAG 2.2 contrast math on opaque sRGB colors: relative luminance and contrast ratio, as defined
/// by {@link https://www.w3.org/TR/WCAG22/#dfn-relative-luminance relative-luminance} and
/// {@link https://www.w3.org/TR/WCAG22/#dfn-contrast-ratio contrast-ratio}.
public final class WcagContrast {

    /// SC 1.4.3 Contrast (Minimum), level AA, for normal text.
    public static final double AA_NORMAL_TEXT = 4.5;

    /// SC 1.4.3 Contrast (Minimum), level AA, for large text (18pt+, or 14pt+ bold).
    public static final double AA_LARGE_TEXT = 3.0;

    /// SC 1.4.11 Non-text Contrast, level AA, for UI components and graphical objects.
    public static final double AA_NON_TEXT = 3.0;

    public static final RgbColor BLACK = new RgbColor(0, 0, 0);

    public static final RgbColor WHITE = new RgbColor(255, 255, 255);

    private WcagContrast() {}

    /// Relative luminance of an sRGB color: 0 for black, 1 for white.
    public static double relativeLuminance(RgbColor color) {
        return 0.2126 * linearize(color.r()) + 0.7152 * linearize(color.g()) + 0.0722 * linearize(color.b());
    }

    /// Contrast ratio between two colors: 1:1 when they are equal, 21:1 for black on white.
    public static double contrastRatio(RgbColor first, RgbColor second) {
        var a = relativeLuminance(first);
        var b = relativeLuminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    /// The better of black and white as text color on the given background. Every opaque sRGB color
    /// reaches at least about 4.58:1 against one of the two, so the result always satisfies SC 1.4.3
    /// for normal text; which of the two wins depends on the background's luminance.
    public static RgbColor readableTextColor(RgbColor background) {
        return contrastRatio(BLACK, background) >= contrastRatio(WHITE, background) ? BLACK : WHITE;
    }

    /// One sRGB channel (0-255) to linear light, per IEC 61966-2-1 as referenced by WCAG 2.2.
    private static double linearize(int channel) {
        var c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
