package app.linkpoint.viewer.world

import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests for `app/src/main/assets/materials/weather_precip.mat` (GitHub issue #47).
 *
 * Ensures `weather_precip.mat` stays compatible with Filament 1.81.0 `filamat-android` GLSL ES 3.00
 * compilation and `WeatherRenderer` uniform/vertex contracts:
 * - No GLSL ES 3.00 reserved keywords used as variable identifiers (e.g. `active`).
 * - Vertex stage reads `material.uv0` / `material.uv1` rather than fragment-only `getUV0()` / `getUV1()`.
 * - `flipUV : false` so signed quad corners in `UV0` (`[-0.5, +0.5]^2`) and seeds in `UV1` are preserved.
 * - All 11 `WeatherRenderer` uniforms are declared with matching types.
 */
class WeatherPrecipMaterialTest {

    private fun readWeatherPrecipMat(): String {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it, "weather_precip.mat") },
            File("materials/weather_precip.mat"),
            File("../materials/weather_precip.mat"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("weather_precip.mat not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `weather_precip mat header and parameters match WeatherRenderer contract`() {
        val parsed = MatFileParser.parse(readWeatherPrecipMat())
        assertEquals("weather_precip", parsed.name)
        assertEquals("unlit", parsed.shadingModel)
        assertEquals("transparent", parsed.blending)
        assertEquals("world", parsed.vertexDomain)
        assertTrue("weather_precip.mat must enable hardware depthCulling", parsed.depthCulling)
        assertEquals("weather_precip.mat must disable depthWrite", false, parsed.depthWrite)
        assertTrue("weather_precip.mat must be doubleSided", parsed.doubleSided)
        assertFalse(
            "weather_precip.mat must set flipUV : false so signed UV0 quad corners [-0.5, +0.5] are not flipped",
            parsed.flipUV,
        )
        assertEquals(listOf("uv0", "uv1"), parsed.requires)

        val expectedParams = mapOf(
            "uCameraPos" to "float3",
            "uVolumeSize" to "float3",
            "uTime" to "float",
            "uDensity" to "float",
            "uKind" to "float",
            "uFallSpeed" to "float",
            "uWindDrift" to "float2",
            "uDropSize" to "float2",
            "uSwayAmp" to "float",
            "uTint" to "float3",
            "uLightningBoost" to "float",
        )
        val actualParams = parsed.parameters.associate { it.name to it.type }
        assertEquals(expectedParams, actualParams)
    }

    @Test
    fun `weather_precip vertex and fragment shaders avoid Filament GLSL ES 300 compilation hazards`() {
        val parsed = MatFileParser.parse(readWeatherPrecipMat())
        val vertex = parsed.vertexCode
        assertNotNull("weather_precip.mat must define a vertex block", vertex)
        val vertexCode = vertex!!

        // Filament's vertex stage exposes UV attributes on MaterialVertexInputs (material.uv0 / material.uv1);
        // getUV0() and getUV1() only exist in the fragment stage.
        assertFalse(
            "vertex shader must not call fragment-only getUV0()",
            vertexCode.contains("getUV0("),
        )
        assertFalse(
            "vertex shader must not call fragment-only getUV1()",
            vertexCode.contains("getUV1("),
        )
        assertTrue(
            "vertex shader must read material.uv0",
            vertexCode.contains("material.uv0"),
        )
        assertTrue(
            "vertex shader must read material.uv1",
            vertexCode.contains("material.uv1"),
        )

        // 'active' is a reserved keyword in GLSL ES 3.00 and causes filamat-android compilation failure.
        val reservedActiveWord = Regex("""\bactive\b""")
        assertFalse(
            "vertex shader must not use GLSL ES 3.00 reserved keyword 'active'",
            reservedActiveWord.containsMatchIn(vertexCode),
        )
        assertFalse(
            "fragment shader must not use GLSL ES 3.00 reserved keyword 'active'",
            reservedActiveWord.containsMatchIn(parsed.fragmentCode),
        )

        // Fragment shader still outputs premultiplied exposed alpha for Filament transparent blending.
        assertTrue(
            "fragment shader must premultiply exposed RGB by finalAlpha",
            parsed.fragmentCode.contains("material.baseColor = vec4(litTint * getExposure() * finalAlpha, finalAlpha);"),
        )
    }
}
