package org.example.gtfsynq.ui.support;

import static org.assertj.core.api.Assertions.*;

import in.virit.color.HexColor;
import in.virit.color.OklchColor;
import in.virit.color.RgbColor;
import org.junit.jupiter.api.Test;

/// The sRGB-to-OKLab bridge: exact at the extremes, and a round trip through the library's own
/// OKLab-to-sRGB conversion for everything in between.
class SrgbOklabTest {

    @Test
    void whiteIsFullLightnessAndBlackIsZero() {
        var white = SrgbOklab.toOklab(WcagContrast.WHITE);
        assertThat(white.l()).isCloseTo(1.0, within(1e-6));
        assertThat(white.a()).isCloseTo(0.0, within(1e-6));
        assertThat(white.b()).isCloseTo(0.0, within(1e-6));

        var black = SrgbOklab.toOklab(WcagContrast.BLACK);
        assertThat(black.l()).isCloseTo(0.0, within(1e-6));
        assertThat(black.a()).isCloseTo(0.0, within(1e-6));
        assertThat(black.b()).isCloseTo(0.0, within(1e-6));
    }

    @Test
    void theRoundTripThroughTheLibraryPreservesTheColor() {
        for (var hex : new String[] {"#4d699b", "#f2f1ef", "#14171d", "#cc6d00", "#808080", "#de9800", "#7fb4ca"}) {
            var original = HexColor.of(hex).toRgbColor();
            var oklch = SrgbOklab.toOklab(original).toOklchColor();
            var back = new OklchColor(oklch.l(), oklch.c(), oklch.h()).toRgbColor();
            assertThat(back.r()).as(hex + " red channel").isCloseTo(original.r(), within(2));
            assertThat(back.g()).as(hex + " green channel").isCloseTo(original.g(), within(2));
            assertThat(back.b()).as(hex + " blue channel").isCloseTo(original.b(), within(2));
        }
    }

    @Test
    void aMidGraySitsNearHalfLightness() {
        // OKLab is perceptual: sRGB mid gray is not L=0.5 but close to 0.6.
        var gray = SrgbOklab.toOklab(new RgbColor(0x80, 0x80, 0x80));
        assertThat(gray.l()).isCloseTo(0.6, within(0.05));
        assertThat(gray.a()).isCloseTo(0.0, within(1e-6));
        assertThat(gray.b()).isCloseTo(0.0, within(1e-6));
    }
}
