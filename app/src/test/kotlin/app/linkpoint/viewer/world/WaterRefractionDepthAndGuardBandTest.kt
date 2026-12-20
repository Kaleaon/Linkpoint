package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral tests for offscreen sampleable-depth fallback resolution, refraction color/depth
 * binding contracts, and `materials/water.mat` view-space offset + reversed-Z depth rejection +
 * water-column depth linearization.
 */
class WaterRefractionDepthAndGuardBandTest {

    private fun waterMatSource(): String {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it, "water.mat") },
            File("materials/water.mat"),
            File("../materials/water.mat"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("materials/water.mat not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun offscreenTargetCreationSucceedsWithHdrAndSampleableDepth() {
        val attempts = mutableListOf<Pair<String, Boolean>>()
        val outcome = resolveOffscreenTargetCreation(
            initialFormat = "R11F_G11F_B10F",
            fallbackFormat = "RGBA8",
            sampleableDepthRequested = true,
            initialSampleableDepth = true,
            tryCreate = { format, sampleDepth ->
                attempts += format to sampleDepth
                true
            },
        )
        assertTrue(outcome.created)
        assertEquals("R11F_G11F_B10F", outcome.colorFormat)
        assertTrue(outcome.sampleableDepth)
        assertEquals(listOf("R11F_G11F_B10F" to true), attempts)
    }

    @Test
    fun offscreenTargetFallsBackToNonSampleableDepthWhilePreservingHdr() {
        val attempts = mutableListOf<Pair<String, Boolean>>()
        val outcome = resolveOffscreenTargetCreation(
            initialFormat = "R11F_G11F_B10F",
            fallbackFormat = "RGBA8",
            sampleableDepthRequested = true,
            initialSampleableDepth = true,
            tryCreate = { format, sampleDepth ->
                attempts += format to sampleDepth
                !sampleDepth
            },
        )
        assertTrue(outcome.created)
        assertEquals("R11F_G11F_B10F", outcome.colorFormat)
        assertFalse(outcome.sampleableDepth)
        assertEquals(
            listOf("R11F_G11F_B10F" to true, "R11F_G11F_B10F" to false),
            attempts,
        )
    }

    @Test
    fun offscreenTargetFallsBackToRgba8WhilePreservingSampleableDepth() {
        val attempts = mutableListOf<Pair<String, Boolean>>()
        val outcome = resolveOffscreenTargetCreation(
            initialFormat = "R11F_G11F_B10F",
            fallbackFormat = "RGBA8",
            sampleableDepthRequested = true,
            initialSampleableDepth = true,
            tryCreate = { format, sampleDepth ->
                attempts += format to sampleDepth
                format == "RGBA8" && sampleDepth
            },
        )
        assertTrue(outcome.created)
        assertEquals("RGBA8", outcome.colorFormat)
        assertTrue(outcome.sampleableDepth)
        assertEquals(
            listOf(
                "R11F_G11F_B10F" to true,
                "R11F_G11F_B10F" to false,
                "RGBA8" to true,
            ),
            attempts,
        )
    }

    @Test
    fun offscreenTargetFallsBackToRgba8AndNonSampleableDepthWhenBothRejected() {
        val attempts = mutableListOf<Pair<String, Boolean>>()
        val outcome = resolveOffscreenTargetCreation(
            initialFormat = "R11F_G11F_B10F",
            fallbackFormat = "RGBA8",
            sampleableDepthRequested = true,
            initialSampleableDepth = true,
            tryCreate = { format, sampleDepth ->
                attempts += format to sampleDepth
                format == "RGBA8" && !sampleDepth
            },
        )
        assertTrue(outcome.created)
        assertEquals("RGBA8", outcome.colorFormat)
        assertFalse(outcome.sampleableDepth)
        assertEquals(
            listOf(
                "R11F_G11F_B10F" to true,
                "R11F_G11F_B10F" to false,
                "RGBA8" to true,
                "RGBA8" to false,
            ),
            attempts,
        )
    }

    @Test
    fun offscreenTargetWithoutSampleableDepthOptInNeverRequestsSampleableDepth() {
        val attempts = mutableListOf<Pair<String, Boolean>>()
        val outcome = resolveOffscreenTargetCreation(
            initialFormat = "R11F_G11F_B10F",
            fallbackFormat = "RGBA8",
            sampleableDepthRequested = false,
            initialSampleableDepth = false,
            tryCreate = { format, sampleDepth ->
                attempts += format to sampleDepth
                format == "RGBA8"
            },
        )
        assertTrue(outcome.created)
        assertEquals("RGBA8", outcome.colorFormat)
        assertFalse(outcome.sampleableDepth)
        assertEquals(
            listOf("R11F_G11F_B10F" to false, "RGBA8" to false),
            attempts,
        )
    }

    @Test
    fun offscreenTargetReturnsFailureWhenAllAllocationsFail() {
        val outcome = resolveOffscreenTargetCreation(
            initialFormat = "R11F_G11F_B10F",
            fallbackFormat = "RGBA8",
            sampleableDepthRequested = true,
            initialSampleableDepth = true,
            tryCreate = { _, _ -> false },
        )
        assertFalse(outcome.created)
        assertEquals("RGBA8", outcome.colorFormat)
        assertFalse(outcome.sampleableDepth)
    }

    @Test
    fun effectiveRefractionDepthUnbindsWheneverColorTextureIsNull() {
        val color = Any()
        val depth = Any()
        assertSame(depth, resolveEffectiveRefractionDepthTexture(color, depth))
        assertNull(resolveEffectiveRefractionDepthTexture(color, null))
        assertNull(resolveEffectiveRefractionDepthTexture(null, depth))
        assertNull(resolveEffectiveRefractionDepthTexture<Any>(null, null))
    }

    @Test
    fun waterShaderDeclaresDepthMapAndViewSpaceProjectionWithReversedZRejection() {
        val src = waterMatSource()
        assertTrue(
            "water.mat declares uRefractionDepthMap sampler2d",
            src.contains("{ type : sampler2d, name : uRefractionDepthMap },"),
        )
        assertTrue(
            "water.mat declares uUseRefractionDepth float with default 0.0",
            src.contains("{ type : float,  name : uUseRefractionDepth, default : 0.0 },"),
        )
        assertTrue(
            "water.mat projects refraction offsets into camera view space",
            src.contains("vec3 worldOffset = vec3(normal.xy, 0.0);") &&
                src.contains("if (dot(refr, refr) > 0.0001) worldOffset = refr - (-viewDir);") &&
                src.contains("vec2 offsetDir = (mat3(getViewFromWorldMatrix()) * worldOffset).xy;"),
        )
        assertTrue(
            "water.mat rejects foreground reversed-Z samples back to un-offset baseRtUv",
            src.contains("highp float waterDepth = viewportCoord.z;") &&
                src.contains("if (depthR > waterDepth) uvR = baseRtUv;") &&
                src.contains("if (depthG > waterDepth) {") &&
                src.contains("if (depthB > waterDepth) uvB = baseRtUv;"),
        )
        assertTrue(
            "water.mat linearizes water and behind-water depth for Beer-Lambert refractFog",
            src.contains("highp float linearizeRefractionDepth(highp float depth)") &&
                src.contains("highp float waterViewZ = linearizeRefractionDepth(waterDepth);") &&
                src.contains("highp float sceneViewZ = linearizeRefractionDepth(depthG);") &&
                src.contains("columnDepth = clamp(waterViewZ - sceneViewZ, 0.0, 100.0);"),
        )
    }
}
