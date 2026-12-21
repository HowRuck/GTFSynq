package org.example.gtfsynq.ui.support;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
        assertEquals(1.0, white.l(), 1e-6);
        assertEquals(0.0, white.a(), 1e-6);
        assertEquals(0.0, white.b(), 1e-6);

        var black = SrgbOklab.toOklab(WcagContrast.BLACK);
        assertEquals(0.0, black.l(), 1e-6);
        assertEquals(0.0, black.a(), 1e-6);
        assertEquals(0.0, black.b(), 1e-6);
    }

    @Test
    void theRoundTripThroughTheLibraryPreservesTheColor() {
        for (var hex : new String[] {"#4d699b", "#f2f1ef", "#14171d", "#cc6d00", "#808080", "#de9800", "#7fb4ca"}) {
            var original = HexColor.of(hex).toRgbColor();
            var oklch = SrgbOklab.toOklab(original).toOklchColor();
            var back = new OklchColor(oklch.l(), oklch.c(), oklch.h()).toRgbColor();
            assertEquals(original.r(), back.r(), 2, hex + " red channel");
            assertEquals(original.g(), back.g(), 2, hex + " green channel");
            assertEquals(original.b(), back.b(), 2, hex + " blue channel");
        }
    }

    @Test
    void aMidGraySitsNearHalfLightness() {
        // OKLab is perceptual: sRGB mid gray is not L=0.5 but close to 0.6.
        var gray = SrgbOklab.toOklab(new RgbColor(0x80, 0x80, 0x80));
        assertEquals(0.6, gray.l(), 0.05);
        assertEquals(0.0, gray.a(), 1e-6);
        assertEquals(0.0, gray.b(), 1e-6);
    }
}
