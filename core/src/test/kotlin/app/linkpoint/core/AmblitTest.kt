package app.linkpoint.core

import app.linkpoint.core.env.Amblit
import org.junit.Assert.*
import org.junit.Test

/**
 * Analytic ambient light — the viewer's `amblit` term (design §6, E-6
 * remainder; pinned official viewer cf58687 — spec-capture
 * browser-task:b4e4cbd9 + my own raw read of `llsettingssky.cpp` at the same
 * commit). Vectors hand-computed (independently re-derived with Python
 * before pinning): `tmpAmbient = amb + (1-amb)*cs*0.5`;
 * `amblit = pow(tmp, 0.9)*0.57`; the non-classic grey is
 * `srgb_to_linear(amblit)` desaturated by the (0.2126, 0.7152, 0.0722)
 * luminance weights and scaled by `sky_ambient_scale` 1.5; the mix is
 * `(1-s)·amblit + s²·probe` (`tapIrradianceMap` `:569/:571`).
 */
class AmblitTest {

    private val eps = 1e-9

    @Test fun tmpAmbientAtHalfCloudShadow() {
        // s259's EnvTest pins the same 0.4375 for sunAmbient — the C++ raise
        // and the shader tmpAmbient share the formula.
        val out = Amblit.tmpAmbient(doubleArrayOf(0.25, 0.25, 0.25), 0.5)
        assertArrayEquals(doubleArrayOf(0.4375, 0.4375, 0.4375), out, eps)
    }

    @Test fun tmpAmbientNoCloudShadowIsAmbient() {
        val out = Amblit.tmpAmbient(doubleArrayOf(0.1, 0.5, 0.9), 0.0)
        assertArrayEquals(doubleArrayOf(0.1, 0.5, 0.9), out, eps)
    }

    @Test fun tmpAmbientFullCloudShadow() {
        val out = Amblit.tmpAmbient(doubleArrayOf(0.25, 0.25, 0.25), 1.0)
        assertArrayEquals(doubleArrayOf(0.625, 0.625, 0.625), out, eps)
    }

    @Test fun tmpAmbientIsPerChannel() {
        val out = Amblit.tmpAmbient(doubleArrayOf(0.1, 0.5, 0.9), 0.5)
        assertArrayEquals(doubleArrayOf(0.325, 0.625, 0.925), out, eps)
    }

    @Test fun amblitRawPins() {
        val at4375 = Amblit.amblitRaw(doubleArrayOf(0.4375, 0.4375, 0.4375))
        assertArrayEquals(doubleArrayOf(0.2708663822776884, 0.2708663822776884, 0.2708663822776884), at4375, 1e-12)
        val at25 = Amblit.amblitRaw(doubleArrayOf(0.25, 0.25, 0.25))
        assertArrayEquals(doubleArrayOf(0.16368951558707745, 0.16368951558707745, 0.16368951558707745), at25, 1e-12)
    }

    @Test fun ambientLightingFactorPins() {
        // Perpendicular normal → 1.0; parallel / anti-parallel → 0.75;
        // |dot| 0.5 → 1 - (0.25)^2 = 0.9375.
        assertEquals(1.0, Amblit.ambientLightingFactor(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0)), eps)
        assertEquals(0.75, Amblit.ambientLightingFactor(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.0, 1.0)), eps)
        assertEquals(0.75, Amblit.ambientLightingFactor(doubleArrayOf(0.0, 0.0, -1.0), doubleArrayOf(0.0, 0.0, 1.0)), eps)
        assertEquals(0.9375, Amblit.ambientLightingFactor(doubleArrayOf(0.0, 0.0, 1.0), doubleArrayOf(0.0, 0.8660254037844386, 0.5)), eps)
    }

    @Test fun amblitGreyPerFrameNoCloud() {
        // Grey 0.25 ambient, no cloud: srgb_to_linear(pow(0.25, 0.9)*0.57) * 1.5.
        assertEquals(0.034345707433052874, Amblit.amblitGreyPerFrame(doubleArrayOf(0.25, 0.25, 0.25), 0.0), 1e-12)
    }

    @Test fun amblitGreyPerFrameHalfCloud() {
        assertEquals(0.08944999032424292, Amblit.amblitGreyPerFrame(doubleArrayOf(0.25, 0.25, 0.25), 0.5), 1e-12)
    }

    @Test fun amblitGreyPerFrameFullCloud() {
        assertEquals(0.1724679879013701, Amblit.amblitGreyPerFrame(doubleArrayOf(0.25, 0.25, 0.25), 1.0), 1e-12)
    }

    @Test fun amblitClassicPerFrameKeepsRgb() {
        // Classic: no decode, no greyscale — raw * 1.5 per channel.
        val out = Amblit.amblitClassicPerFrame(doubleArrayOf(0.25, 0.25, 0.25), 0.5)
        assertArrayEquals(doubleArrayOf(0.4062995734165326, 0.4062995734165326, 0.4062995734165326), out, 1e-12)
    }

    @Test fun probeMixWeightsPins() {
        assertEquals(0.0, Amblit.probeMixWeights(1.0).amblitWeight, eps)
        assertEquals(1.0, Amblit.probeMixWeights(1.0).probeWeight, eps)
        assertEquals(1.0, Amblit.probeMixWeights(0.0).amblitWeight, eps)
        assertEquals(0.0, Amblit.probeMixWeights(0.0).probeWeight, eps)
        // Half scale: half amblit, quarter probe — the s^2 probe weight.
        assertEquals(0.5, Amblit.probeMixWeights(0.5).amblitWeight, eps)
        assertEquals(0.25, Amblit.probeMixWeights(0.5).probeWeight, eps)
        // Above 1: amblit already 0, the probe keeps its raw scale.
        assertEquals(0.0, Amblit.probeMixWeights(1.5).amblitWeight, eps)
        assertEquals(1.5, Amblit.probeMixWeights(1.5).probeWeight, eps)
        // Below 0 clamps to pure amblit.
        assertEquals(1.0, Amblit.probeMixWeights(-0.5).amblitWeight, eps)
        assertEquals(0.0, Amblit.probeMixWeights(-0.5).probeWeight, eps)
    }

    @Test fun mixAmblitProbePins() {
        val out = Amblit.mixAmblitProbe(
            doubleArrayOf(0.1, 0.2, 0.3),
            doubleArrayOf(0.4, 0.5, 0.6),
            0.5,
        )
        assertArrayEquals(doubleArrayOf(0.15, 0.225, 0.30), out, eps)
        // s = 1 is pure probe; s = 0 is pure amblit.
        assertArrayEquals(
            doubleArrayOf(0.4, 0.5, 0.6),
            Amblit.mixAmblitProbe(doubleArrayOf(0.1, 0.2, 0.3), doubleArrayOf(0.4, 0.5, 0.6), 1.0),
            eps,
        )
        assertArrayEquals(
            doubleArrayOf(0.1, 0.2, 0.3),
            Amblit.mixAmblitProbe(doubleArrayOf(0.1, 0.2, 0.3), doubleArrayOf(0.4, 0.5, 0.6), 0.0),
            eps,
        )
    }

    @Test fun probeScaleForAssetPins() {
        // Absent key (legacy / auto-adjust sky) → 1.0; present key → the value.
        assertEquals(1.0, Amblit.probeScaleForAsset(null), eps)
        assertEquals(0.75, Amblit.probeScaleForAsset(0.75), eps)
    }

    @Test fun resolveBindDefaultSkyIsPureProbe() {
        // The built-in default sky (ambient 0.25, cloud_shadow 0.2699, s = 1.0):
        // the additive vanishes and the probe carries the diffuse.
        val bind = Amblit.resolveBind(doubleArrayOf(0.25, 0.25, 0.25), 0.2699, 1.0)
        assertEquals(0.06071076308473411, bind.grey, 1e-12)
        assertEquals(0.0, bind.amblitWeight, eps)
        assertEquals(1.0, bind.probeWeight, eps)
    }

    @Test fun resolveBindWeightsFollowTheMix() {
        // s = 0 is pure amblit; s = 0.5 is half amblit, quarter probe; s = 2 keeps
        // scaling the probe up (the viewer's raw pre-scale); s < 0 clamps to pure amblit.
        val zero = Amblit.resolveBind(doubleArrayOf(0.25, 0.25, 0.25), 0.0, 0.0)
        assertEquals(1.0, zero.amblitWeight, eps)
        assertEquals(0.0, zero.probeWeight, eps)
        val half = Amblit.resolveBind(doubleArrayOf(0.25, 0.25, 0.25), 0.0, 0.5)
        assertEquals(0.5, half.amblitWeight, eps)
        assertEquals(0.25, half.probeWeight, eps)
        val two = Amblit.resolveBind(doubleArrayOf(0.25, 0.25, 0.25), 0.0, 2.0)
        assertEquals(0.0, two.amblitWeight, eps)
        assertEquals(2.0, two.probeWeight, eps)
        val neg = Amblit.resolveBind(doubleArrayOf(0.25, 0.25, 0.25), 0.0, -0.5)
        assertEquals(1.0, neg.amblitWeight, eps)
        assertEquals(0.0, neg.probeWeight, eps)
    }

    @Test fun resolveBindGreyIsThePerFrameGrey() {
        // The grey is the composition, not a second formula: it equals
        // amblitGreyPerFrame for the same ambient + cloud shadow.
        val ambient = doubleArrayOf(0.1, 0.5, 0.9)
        val bind = Amblit.resolveBind(ambient, 0.5, 0.5)
        assertEquals(Amblit.amblitGreyPerFrame(ambient, 0.5), bind.grey, 1e-12)
    }
}
