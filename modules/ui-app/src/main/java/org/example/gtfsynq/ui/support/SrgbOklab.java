package org.example.gtfsynq.ui.support;

import in.virit.color.OklabColor;
import in.virit.color.RgbColor;

/// sRGB to OKLab, the conversion direction {@code in.virit:color} does not offer (it converts OKLab
/// to sRGB only). The matrices are Björn Ottosson's reference implementation
/// ({@link https://bottosson.github.io/posts/oklab/}), the same ones CSS Color 4 cites; the round trip
/// through the library's own OKLab-to-sRGB conversion is what {@code SrgbOklabTest} asserts.
final class SrgbOklab {

    private SrgbOklab() {}

    /// Converts an opaque sRGB color to OKLab. Alpha is dropped: contrast work is on opaque colors.
    static OklabColor toOklab(RgbColor color) {
        var r = linearize(color.r());
        var g = linearize(color.g());
        var b = linearize(color.b());

        var l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        var m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        var s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);

        return new OklabColor(
                0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
    }

    /// One sRGB channel (0-255) to linear light, per IEC 61966-2-1.
    private static double linearize(int channel) {
        var c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
