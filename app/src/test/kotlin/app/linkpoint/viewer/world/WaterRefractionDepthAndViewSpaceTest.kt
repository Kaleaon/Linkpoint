package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral and shader-contract tests for view-space refraction UV offsets,
 * coupled color+depth binding, and guard-band synchronization across mono
 * and stereoscopic refraction passes.
 */
class WaterRefractionDepthAndViewSpaceTest {

    private fun waterMat(): String {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it) },
            File("materials"),
            File("../materials"),
        )
        val dir = candidates.firstOrNull { it.isDirectory }
            ?: throw AssertionError("materials dir not found; tried: ${candidates.joinToString()}")
        val f = File(dir, "water.mat")
        assertTrue("water.mat missing under $dir", f.isFile)
        return f.readText()
    }

    @Test fun waterShaderDeclaresSampleableDepthUniforms() {
        val src = waterMat()
        assertTrue(
            "uRefractionDepthMap declared as sampler2d",
            src.contains("{ type : sampler2d, name : uRefractionDepthMap },"),
        )
        assertTrue(
            "uUseRefractionDepth declared as float with default 0.0",
            src.contains("{ type : float,  name : uUseRefractionDepth, default : 0.0 },"),
        )
    }

    @Test fun waterShaderProjectsSimpleAndIorOffsetsInViewSpace() {
        val src = waterMat()
        assertTrue(
            "SIMPLE mode uses horizontal wave normal perturbation",
            src.contains("vec3 worldOffset = vec3(normal.xy, 0.0);"),
        )
        assertTrue(
            "IOR mode uses Snell refraction delta refr - (-viewDir)",
            src.contains("if (dot(refr, refr) > 0.0001) worldOffset = refr - (-viewDir);"),
        )
        assertTrue(
            "offset direction transforms worldOffset into camera view space",
            src.contains("vec2 offsetDir = (mat3(getViewFromWorldMatrix()) * worldOffset).xy;"),
        )
    }

    @Test fun waterShaderRejectsForegroundSamplesAndComputesWaterColumnThickness() {
        val src = waterMat()
        assertTrue(
            "linearizeRefractionDepth uses Filament getViewFromClipMatrix",
            src.contains("highp float linearizeRefractionDepth(highp float depth)") &&
                src.contains("highp mat4 p = getViewFromClipMatrix();"),
        )
        assertTrue(
            "reversed-Z foreground samples fall back to un-offset baseRtUv",
            src.contains("highp float waterDepth = viewportCoord.z;") &&
                src.contains("if (materialParams.uUseRefractionDepth > 0.5) {") &&
                src.contains("if (depthR > waterDepth) uvR = baseRtUv;") &&
                src.contains("if (depthG > waterDepth) {") &&
                src.contains("if (depthB > waterDepth) uvB = baseRtUv;"),
        )
        assertTrue(
            "linearized water-column thickness feeds refractFog with uRefractionDepth fallback",
            src.contains("float columnDepth = max(materialParams.uRefractionDepth, 0.01);") &&
                src.contains("highp float waterViewZ = linearizeRefractionDepth(waterDepth);") &&
                src.contains("highp float sceneViewZ = linearizeRefractionDepth(depthG);") &&
                src.contains("columnDepth = clamp(waterViewZ - sceneViewZ, 0.0, 100.0);") &&
                src.contains("float refractFog = 1.0 - exp(-materialParams.uFogDensity * 0.6 * columnDepth);"),
        )
    }

    @Test fun refractionTextureBindCouplesColorAndDepthLifecycle() {
        val colorA = Any()
        val depthA = Any()
        val depthB = Any()

        // Initial bind of color + depth marks both changed and active.
        val first = resolveRefractionTextureBind(colorA, null, depthA, null)
        assertTrue(first.colorChanged)
        assertSame(colorA, first.colorTexture)
        assertTrue(first.useRefraction)
        assertTrue(first.depthChanged)
        assertSame(depthA, first.depthTexture)
        assertTrue(first.useRefractionDepth)

        // Identical bind is a no-op for both slots.
        val noop = resolveRefractionTextureBind(colorA, colorA, depthA, depthA)
        assertFalse(noop.colorChanged)
        assertFalse(noop.depthChanged)

        // Depth-only replacement updates only the depth slot.
        val depthOnly = resolveRefractionTextureBind(colorA, colorA, depthB, depthA)
        assertFalse(depthOnly.colorChanged)
        assertTrue(depthOnly.depthChanged)
        assertSame(depthB, depthOnly.depthTexture)
        assertTrue(depthOnly.useRefractionDepth)

        // Color-only fallback (depth == null) keeps color active and disables depth.
        val colorOnly = resolveRefractionTextureBind(colorA, colorA, null, depthB)
        assertFalse(colorOnly.colorChanged)
        assertTrue(colorOnly.useRefraction)
        assertTrue(colorOnly.depthChanged)
        assertNull(colorOnly.depthTexture)
        assertFalse(colorOnly.useRefractionDepth)

        // Unbinding color (null) forces depth to unbind even if caller passes non-null depth.
        val unbindBoth = resolveRefractionTextureBind(null, colorA, depthA, depthA)
        assertTrue(unbindBoth.colorChanged)
        assertNull(unbindBoth.colorTexture)
        assertFalse(unbindBoth.useRefraction)
        assertTrue(unbindBoth.depthChanged)
        assertNull(unbindBoth.depthTexture)
        assertFalse(unbindBoth.useRefractionDepth)
    }

    @Test fun refractionGuardBandSyncTracksStateAndInvalidatesOnlyOnToggle() {
        val sync = RefractionGuardBandSync()
        assertFalse(sync.enabled)

        // Enabling guard bands (High/Ultra preset) reports a state change for target invalidation.
        assertTrue(sync.update(true))
        assertTrue(sync.enabled)

        // Re-applying the same state returns false so cached targets are not invalidated unnecessarily.
        assertFalse(sync.update(true))
        assertTrue(sync.enabled)

        // Disabling guard bands (Low/Medium preset) reports a state change for target invalidation.
        assertTrue(sync.update(false))
        assertFalse(sync.enabled)

        // Re-applying disabled is a no-op.
        assertFalse(sync.update(false))
        assertFalse(sync.enabled)
    }
}
