package org.example.gtfsynq.ui.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import in.virit.color.HexColor;
import in.virit.color.RgbColor;
import org.junit.jupiter.api.Test;

/// The WCAG 2.2 contrast math against published reference values.
class WcagContrastTest {

    @Test
    void blackOnWhiteIs21To1() {
        assertEquals(21.0, WcagContrast.contrastRatio(WcagContrast.BLACK, WcagContrast.WHITE), 1e-9);
    }

    @Test
    void aColorAgainstItselfIs1To1() {
        var gray = new RgbColor(0x80, 0x80, 0x80);
        assertEquals(1.0, WcagContrast.contrastRatio(gray, gray), 1e-9);
    }

    @Test
    void theClassicGrayOnWhiteMeasures4_54() {
        // #767676 on white is the canonical "just passes AA" example, published as 4.54:1.
        var gray = HexColor.of("#767676").toRgbColor();
        assertEquals(4.5422, WcagContrast.contrastRatio(gray, WcagContrast.WHITE), 0.001);
    }

    @Test
    void theRatioIsSymmetric() {
        var accent = HexColor.of("#4d699b").toRgbColor();
        var background = HexColor.of("#f2f1ef").toRgbColor();
        assertEquals(
                WcagContrast.contrastRatio(accent, background), WcagContrast.contrastRatio(background, accent), 1e-12);
    }

    @Test
    void readableTextColorPicksBlackOnLightAndWhiteOnDark() {
        assertEquals(
                WcagContrast.BLACK,
                WcagContrast.readableTextColor(HexColor.of("#f2f1ef").toRgbColor()));
        assertEquals(
                WcagContrast.WHITE,
                WcagContrast.readableTextColor(HexColor.of("#14171d").toRgbColor()));
    }

    @Test
    void everyOpaqueColorCarriesOneOfTheExtremeTextColorsAtAA() {
        // The reason "text on accent" can always be satisfied: black or white reaches at least
        // ~4.58:1 on any opaque sRGB color, so the better of the two always passes 4.5:1.
        for (var r = 0; r <= 255; r += 51) {
            for (var g = 0; g <= 255; g += 51) {
                for (var b = 0; b <= 255; b += 51) {
                    var color = new RgbColor(r, g, b);
                    var best = Math.max(
                            WcagContrast.contrastRatio(WcagContrast.BLACK, color),
                            WcagContrast.contrastRatio(WcagContrast.WHITE, color));
                    assertTrue(
                            best >= WcagContrast.AA_NORMAL_TEXT,
                            "rgb(" + r + "," + g + "," + b + ") reaches only " + best + ":1");
                }
            }
        }
    }
}
