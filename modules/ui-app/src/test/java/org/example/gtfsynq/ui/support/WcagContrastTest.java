package org.example.gtfsynq.ui.support;

import static org.assertj.core.api.Assertions.*;

import in.virit.color.HexColor;
import in.virit.color.RgbColor;
import org.junit.jupiter.api.Test;

/// The WCAG 2.2 contrast math against published reference values.
class WcagContrastTest {

    @Test
    void blackOnWhiteIs21To1() {
        assertThat(WcagContrast.contrastRatio(WcagContrast.BLACK, WcagContrast.WHITE))
                .isCloseTo(21.0, within(1e-9));
    }

    @Test
    void aColorAgainstItselfIs1To1() {
        var gray = new RgbColor(0x80, 0x80, 0x80);
        assertThat(WcagContrast.contrastRatio(gray, gray)).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void theClassicGrayOnWhiteMeasures4_54() {
        // #767676 on white is the canonical "just passes AA" example, published as 4.54:1.
        var gray = HexColor.of("#767676").toRgbColor();
        assertThat(WcagContrast.contrastRatio(gray, WcagContrast.WHITE)).isCloseTo(4.5422, within(0.001));
    }

    @Test
    void theRatioIsSymmetric() {
        var accent = HexColor.of("#4d699b").toRgbColor();
        var background = HexColor.of("#f2f1ef").toRgbColor();
        assertThat(WcagContrast.contrastRatio(background, accent))
                .isCloseTo(WcagContrast.contrastRatio(accent, background), within(1e-12));
    }

    @Test
    void readableTextColorPicksBlackOnLightAndWhiteOnDark() {
        assertThat(WcagContrast.readableTextColor(HexColor.of("#f2f1ef").toRgbColor()))
                .isEqualTo(WcagContrast.BLACK);
        assertThat(WcagContrast.readableTextColor(HexColor.of("#14171d").toRgbColor()))
                .isEqualTo(WcagContrast.WHITE);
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
                    assertThat(best >= WcagContrast.AA_NORMAL_TEXT)
                            .as("rgb(" + r + "," + g + "," + b + ") reaches only " + best + ":1")
                            .isTrue();
                }
            }
        }
    }
}
