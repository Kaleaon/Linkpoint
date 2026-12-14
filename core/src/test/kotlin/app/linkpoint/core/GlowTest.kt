package app.linkpoint.core

import app.linkpoint.core.scene.GLOW_DEFAULT
import app.linkpoint.core.scene.GLOW_FILAMENT_LEVELS_MAX
import app.linkpoint.core.scene.GLOW_FILAMENT_LEVELS_MIN
import app.linkpoint.core.scene.GLOW_HDR_DEFAULT
import app.linkpoint.core.scene.GLOW_ITERATIONS_DEFAULT
import app.linkpoint.core.scene.GLOW_LUM_WEIGHTS_DEFAULT
import app.linkpoint.core.scene.GLOW_MAX_EXTRACT_ALPHA_DEFAULT
import app.linkpoint.core.scene.GLOW_MIN_LUMINANCE_DEFAULT
import app.linkpoint.core.scene.GLOW_NOISE_DEFAULT
import app.linkpoint.core.scene.GLOW_RESOLUTION_POW_DEFAULT
import app.linkpoint.core.scene.GLOW_STRENGTH_DEFAULT
import app.linkpoint.core.scene.GLOW_WARMTH_AMOUNT_DEFAULT
import app.linkpoint.core.scene.GLOW_WARMTH_WEIGHTS_DEFAULT
import app.linkpoint.core.scene.GLOW_WIDTH_DEFAULT
import app.linkpoint.core.scene.GlowSettings
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.canRenderAsMask
import app.linkpoint.core.scene.glowAlphaByte
import app.linkpoint.core.scene.glowBlurDelta
import app.linkpoint.core.scene.isGlowFace
import app.linkpoint.core.scene.glowBlurPassCount
import app.linkpoint.core.scene.glowBufferResolution
import app.linkpoint.core.scene.glowExtractAlpha
import app.linkpoint.core.scene.glowExtractLuminance
import app.linkpoint.core.scene.glowExtractWarmth
import app.linkpoint.core.scene.resolveGlowBloom
import org.junit.Assert.*
import org.junit.Test

/**
 * Glow / bloom (design §6, E-5; pinned official viewer cf58687 —
 * spec-capture browser-task:29bf4cd3): the viewer `RenderGlow*` defaults
 * (`settings.xml:8970–9109`), the glow-buffer resolution clamp
 * (`createGLBuffers`, 512), the blur kernel (`generateGlow`, iterations ×
 * 2) and delta (`width / glow_res`, halved when pow < 9), the extract's
 * luminance/warmth/alpha terms (`glowExtractF.glsl:48–49/:61`, with the
 * hardcoded 9999 `minLuminance` making the auto-glow path inert at the
 * defaults), and the Filament bloom mapping (`Options.h`, v1.81.0). All
 * expected values below are hand-computed from the formulas, not copied
 * from a run.
 */
class GlowTest {
    private fun assertFloatEquals(expected: Float, actual: Float, delta: Float = 1e-6f) =
        assertEquals(expected.toDouble(), actual.toDouble(), delta.toDouble())

    // ---- viewer defaults ----

    @Test fun defaultsMatchSettingsXml() {
        val s = GlowSettings()
        assertTrue(s.enabled)
        assertEquals(GLOW_DEFAULT, s.enabled)
        assertEquals(2, s.iterations)
        assertEquals(GLOW_ITERATIONS_DEFAULT, s.iterations)
        assertEquals(Vec3(1f, 0f, 0f), s.lumWeights)
        assertEquals(GLOW_LUM_WEIGHTS_DEFAULT, s.lumWeights)
        assertFloatEquals(0.25f, s.maxExtractAlpha)
        assertEquals(GLOW_MAX_EXTRACT_ALPHA_DEFAULT, s.maxExtractAlpha)
        assertFloatEquals(9999f, s.minLuminance)
        assertEquals(GLOW_MIN_LUMINANCE_DEFAULT, s.minLuminance)
        assertEquals(9, s.resolutionPow)
        assertEquals(GLOW_RESOLUTION_POW_DEFAULT, s.resolutionPow)
        assertFalse(s.hdr)
        assertEquals(GLOW_HDR_DEFAULT, s.hdr)
        assertFloatEquals(0.325f, s.strength)
        assertEquals(GLOW_STRENGTH_DEFAULT, s.strength)
        assertFloatEquals(0f, s.warmthAmount)
        assertEquals(GLOW_WARMTH_AMOUNT_DEFAULT, s.warmthAmount)
        assertEquals(Vec3(1f, 0.5f, 0.7f), s.warmthWeights)
        assertEquals(GLOW_WARMTH_WEIGHTS_DEFAULT, s.warmthWeights)
        assertFloatEquals(1.3f, s.width)
        assertEquals(GLOW_WIDTH_DEFAULT, s.width)
        assertTrue(s.noise)
        assertEquals(GLOW_NOISE_DEFAULT, s.noise)
    }

    // ---- buffer resolution (createGLBuffers clamp, 512) ----

    @Test fun bufferResolutionDefaultPowIs512() {
        assertEquals(512, glowBufferResolution(9))
    }

    @Test fun bufferResolutionClampsAt512() {
        assertEquals(512, glowBufferResolution(10))
        assertEquals(512, glowBufferResolution(30))
    }

    @Test fun bufferResolutionLowerPows() {
        assertEquals(256, glowBufferResolution(8))
        assertEquals(1, glowBufferResolution(0))
        assertEquals(1, glowBufferResolution(-1))
    }

    // ---- blur kernel ----

    @Test fun blurPassCountIsIterationsTimesTwo() {
        assertEquals(4, glowBlurPassCount(2))
        assertEquals(2, glowBlurPassCount(1))
        assertEquals(0, glowBlurPassCount(0))
    }

    @Test fun blurDeltaDefault() {
        // 1.3 / 512, no halving at pow 9.
        assertFloatEquals(1.3f / 512f, glowBlurDelta(1.3f, 9), 1e-7f)
    }

    @Test fun blurDeltaHalvedBelowPow9() {
        // 1.3 / 256 halved = 1.3 / 512 — the same value as pow 9 by
        // construction, which is what makes the halving rule checkable.
        assertFloatEquals(1.3f / 512f, glowBlurDelta(1.3f, 8), 1e-7f)
        assertFloatEquals(1.3f / 512f, glowBlurDelta(1.3f, 9), 1e-7f)
    }

    @Test fun blurDeltaUses1024ClampAbovePow9() {
        // pow 10: glow_res clamps at 1024 in generateGlow (not 512), no halving.
        assertFloatEquals(1.3f / 1024f, glowBlurDelta(1.3f, 10), 1e-7f)
    }

    // ---- extract terms ----

    @Test fun extractLuminanceIsZeroAtDefaultMinLuminance() {
        // minLuminance 9999: any real colour smoothsteps to 0 — the
        // auto-glow path never triggers at the defaults.
        assertFloatEquals(0f, glowExtractLuminance(Vec3(1f, 1f, 1f), Vec3(1f, 0f, 0f), 9999f))
        assertFloatEquals(0f, glowExtractLuminance(Vec3(1f, 0f, 0f), Vec3(1f, 0f, 0f), 9999f))
    }

    @Test fun extractLuminanceUsesRedChannelWeights() {
        // dot((1,0,0),(1,0,0)) = 1.0; smoothstep(0.5, 1.5, 1.0): t = 0.5 → 0.5.
        assertFloatEquals(0.5f, glowExtractLuminance(Vec3(1f, 0f, 0f), Vec3(1f, 0f, 0f), 0.5f))
        // dot((0.2,0,0),(1,0,0)) = 0.2 < 0.5 → 0.
        assertFloatEquals(0f, glowExtractLuminance(Vec3(0.2f, 0f, 0f), Vec3(1f, 0f, 0f), 0.5f))
        // Green contributes nothing with the default (1,0,0) weights.
        assertFloatEquals(0f, glowExtractLuminance(Vec3(0f, 1f, 0f), Vec3(1f, 0f, 0f), 0.5f))
    }

    @Test fun extractWarmthUsesMaxWeightedChannel() {
        // max(1*1, 0, 0) = 1.0 → smoothstep(0.5, 1.5, 1.0) = 0.5.
        assertFloatEquals(0.5f, glowExtractWarmth(Vec3(1f, 0f, 0f), Vec3(1f, 0.5f, 0.7f), 0.5f))
        // Green: max(0, 1*0.5, 0) = 0.5 → smoothstep edge → 0.
        assertFloatEquals(0f, glowExtractWarmth(Vec3(0f, 1f, 0f), Vec3(1f, 0.5f, 0.7f), 0.5f))
    }

    @Test fun extractAlphaIsImageAlphaAtDefaults() {
        // lum = warmth = 0 at minLuminance 9999 → max(col.a, 0) = col.a.
        assertFloatEquals(0.6f, glowExtractAlpha(0.6f, 0f, 0f, 0.25f, 0f))
        assertFloatEquals(0f, glowExtractAlpha(0f, 0f, 0f, 0.25f, 0f))
    }

    @Test fun extractAlphaMixesLumAndWarmth() {
        // lum path only: max(0.1, 0.5 * 0.25) = 0.125.
        assertFloatEquals(0.125f, glowExtractAlpha(0.1f, 0.5f, 0f, 0.25f, 0f))
        // Warmth path only: max(0.0, 1.0 * 0.25) = 0.25.
        assertFloatEquals(0.25f, glowExtractAlpha(0f, 0f, 1f, 0.25f, 1f))
        // Half mix: (0.4 + 0.8) / 2 = 0.6 → 0.6 * 0.25 = 0.15 beats 0.1.
        assertFloatEquals(0.15f, glowExtractAlpha(0.1f, 0.4f, 0.8f, 0.25f, 0.5f))
        // Image alpha wins when it is larger than the extraction.
        assertFloatEquals(0.9f, glowExtractAlpha(0.9f, 0.5f, 0f, 0.25f, 0f))
    }

    // ---- Filament mapping ----

    @Test fun resolveBloomDefaults() {
        val o = resolveGlowBloom(true)
        assertTrue(o.enabled)
        assertFloatEquals(0.325f, o.strength)
        assertEquals(512, o.resolution)
        assertEquals(4, o.levels)
        assertTrue(o.threshold)
        assertTrue(o.blendAdditive)
    }

    @Test fun resolveBloomDisabledKeepsShape() {
        val o = resolveGlowBloom(false)
        assertFalse(o.enabled)
        assertFloatEquals(0.325f, o.strength)
        assertEquals(512, o.resolution)
        assertEquals(4, o.levels)
    }

    @Test fun resolveBloomClampsStrengthAndLevels() {
        // Strength clamps into Filament's 0–1 range.
        assertFloatEquals(1f, resolveGlowBloom(true, GlowSettings(strength = 2f)).strength)
        assertFloatEquals(0f, resolveGlowBloom(true, GlowSettings(strength = -1f)).strength)
        // Levels clamp into Filament's 3–12 range: 0 iterations → 0 passes → 3.
        assertEquals(GLOW_FILAMENT_LEVELS_MIN, resolveGlowBloom(true, GlowSettings(iterations = 0)).levels)
        // 10 iterations → 20 passes → 12.
        assertEquals(GLOW_FILAMENT_LEVELS_MAX, resolveGlowBloom(true, GlowSettings(iterations = 10)).levels)
    }

    @Test fun resolveBloomResolutionFollowsPow() {
        assertEquals(256, resolveGlowBloom(true, GlowSettings(resolutionPow = 8)).resolution)
        assertEquals(512, resolveGlowBloom(true, GlowSettings(resolutionPow = 10)).resolution)
    }

    // ---- PASS_GLOW registration + emissive alpha (design §6, E-5; session 258,
    // spec-capture browser-task:a4cc2a35; pinned llvovolume.cpp:6940–6950,
    // llface.cpp:1162/:2133–2171) ----

    @Test fun glowFaceRegistrationRule() {
        // The viewer registers a face into PASS_GLOW / PASS_GLTF_GLOW when it
        // is not an alpha face, glow rendering is on, and its TE glow is
        // positive — each leg of the conjunction independently gates it.
        assertTrue(isGlowFace(isAlpha = false, glowOn = true, glow = 0.5f))
        assertTrue(isGlowFace(isAlpha = false, glowOn = true, glow = 1.0f))
        assertFalse(isGlowFace(isAlpha = true, glowOn = true, glow = 0.5f))
        assertFalse(isGlowFace(isAlpha = false, glowOn = false, glow = 0.5f))
        assertFalse(isGlowFace(isAlpha = false, glowOn = true, glow = 0f))
        assertFalse(isGlowFace(isAlpha = false, glowOn = true, glow = -0.5f))
    }

    @Test fun glowAlphaByteEncodesZeroTo255() {
        // llface.cpp:2143: glow = (U8)llclamp((S32)(tep->getGlow() * 255), 0, 255).
        // The (S32) cast truncates toward zero, so 0.5 encodes as 127, not 128.
        assertEquals(0, glowAlphaByte(0f))
        assertEquals(127, glowAlphaByte(0.5f))
        assertEquals(255, glowAlphaByte(1.0f))
        assertEquals(254, glowAlphaByte(0.999f))
        assertEquals(255, glowAlphaByte(1.5f))
        assertEquals(0, glowAlphaByte(-0.1f))
    }

    @Test fun maskGlowLegBlocksMasking() {
        // canRenderAsMask (llface.cpp:1192–1194): "glowing masks are hard to
        // implement - don't mask". Only the glow leg is pinned here — face
        // alpha == 1.0 and texture-is-alpha-mask are caller-side.
        assertTrue(canRenderAsMask(0f))
        assertFalse(canRenderAsMask(0.001f))
        assertFalse(canRenderAsMask(0.5f))
    }
}
