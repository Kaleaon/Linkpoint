package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderCatalogTestFixtures
import app.linkpoint.viewer.world.gles.GlesShaderLibrary
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Behavioral & contract tests for the Filament `avatar_silhouette.mat` shader,
 * [AvatarSilhouetteBindingLogic] uniform guards, OpenGL ES `AVATAR_SILHOUETTE`
 * paired ES 3.0 / ES 2.0 shaders, and [GlesDrawListPlanner] silhouette routing.
 */
class AvatarSilhouetteShaderAndBindingTest {

    private fun readAvatarSilhouetteMat(): String {
        val prop = System.getProperty("linkpoint.materials.dir")
        val candidates = listOfNotNull(
            prop?.let { File(it, "avatar_silhouette.mat") },
            File("materials/avatar_silhouette.mat"),
            File("../materials/avatar_silhouette.mat"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("avatar_silhouette.mat not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `avatar_silhouette mat header, uniforms, and skinning variant contract match Filament requirements`() {
        val matSource = readAvatarSilhouetteMat()
        val parsed = MatFileParser.parse(matSource)
        assertEquals("avatar_silhouette", parsed.name)
        assertEquals("unlit", parsed.shadingModel)
        assertEquals("transparent", parsed.blending)
        assertEquals("avatar_silhouette.mat must disable depthWrite", false, parsed.depthWrite)
        assertTrue("avatar_silhouette.mat must enable depthCulling", parsed.depthCulling)
        assertFalse(
            "avatar_silhouette.mat must not filter out skinning variant",
            "skinning" in parsed.variantFilter,
        )

        val expectedParams = mapOf(
            "uSilhouetteColor" to "float4",
            "uFillColor" to "float4",
            "uFresnelPower" to "float",
            "uRimIntensity" to "float",
            "uRevealHeight" to "float",
            "uRevealEdgeWidth" to "float",
            "uNormalOffset" to "float",
            "uLightweightMode" to "float",
            "uPulsePhase" to "float",
        )
        val actualParams = parsed.parameters.associate { it.name to it.type }
        assertEquals(expectedParams, actualParams)
        assertTrue(
            "uSilhouetteColor default must use linear-space RGB with linear alpha",
            "name : uSilhouetteColor, default : [0.083535, 0.570482, 1.0, 0.90]" in matSource,
        )
        assertTrue(
            "uFillColor default must use linear-space RGB with linear alpha",
            "name : uFillColor, default : [0.010023, 0.046964, 0.119280, 0.22]" in matSource,
        )

        assertNotNull("avatar_silhouette.mat must define vertex block for normal extrusion", parsed.vertexCode)
        assertTrue(
            "vertex shader must offset along worldNormal using uNormalOffset",
            parsed.vertexCode!!.contains("uNormalOffset"),
        )
        assertTrue(
            "fragment shader must clip below uRevealHeight",
            parsed.fragmentCode.contains("uRevealHeight") && parsed.fragmentCode.contains("discard"),
        )
        assertTrue(
            "fragment shader must support uLightweightMode fallback",
            parsed.fragmentCode.contains("uLightweightMode"),
        )
        assertTrue(
            "fragment shader must compute Fresnel rim from view & normal",
            parsed.fragmentCode.contains("getWorldCameraPosition") &&
                parsed.fragmentCode.contains("variable_worldNrm") &&
                parsed.fragmentCode.contains("uFresnelPower"),
        )
    }

    @Test
    fun `AvatarSilhouetteBindingLogic guards every uniform via hasParameter`() {
        val writtenFloats = mutableMapOf<String, Float>()
        val writtenFloat4s = mutableMapOf<String, List<Float>>()

        // 1. Full parameter availability -> writes all 9 uniforms.
        AvatarSilhouetteBindingLogic.applySilhouetteParams(
            hasParameter = { true },
            revealHeight = 24.5f,
            lightweightMode = false,
            normalOffset = 0.005f,
            pulsePhase = 1.25f,
            setFloat = { name, value -> writtenFloats[name] = value },
            setFloat4 = { name, r, g, b, a -> writtenFloat4s[name] = listOf(r, g, b, a) },
        )
        assertEquals(7, writtenFloats.size)
        assertEquals(2, writtenFloat4s.size)
        val silColor = writtenFloat4s[AvatarSilhouetteBindingLogic.PARAM_SILHOUETTE_COLOR]!!
        assertEquals(DynamicSH.srgbToLinear(AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_R.toDouble()).toFloat(), silColor[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_G.toDouble()).toFloat(), silColor[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_B.toDouble()).toFloat(), silColor[2], 1e-6f)
        assertEquals(AvatarSilhouetteBindingLogic.DEFAULT_SILHOUETTE_A, silColor[3], 1e-6f)
        val fillColor = writtenFloat4s[AvatarSilhouetteBindingLogic.PARAM_FILL_COLOR]!!
        assertEquals(DynamicSH.srgbToLinear(AvatarSilhouetteBindingLogic.DEFAULT_FILL_R.toDouble()).toFloat(), fillColor[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(AvatarSilhouetteBindingLogic.DEFAULT_FILL_G.toDouble()).toFloat(), fillColor[1], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(AvatarSilhouetteBindingLogic.DEFAULT_FILL_B.toDouble()).toFloat(), fillColor[2], 1e-6f)
        assertEquals(AvatarSilhouetteBindingLogic.DEFAULT_FILL_A, fillColor[3], 1e-6f)
        assertEquals(24.5f, writtenFloats[AvatarSilhouetteBindingLogic.PARAM_REVEAL_HEIGHT]!!, 1e-4f)
        assertEquals(0.0f, writtenFloats[AvatarSilhouetteBindingLogic.PARAM_LIGHTWEIGHT_MODE]!!, 1e-4f)
        assertEquals(0.005f, writtenFloats[AvatarSilhouetteBindingLogic.PARAM_NORMAL_OFFSET]!!, 1e-5f)

        // 2. Partial/empty material (e.g. fallback material missing custom uniforms) -> zero writes, no throw.
        writtenFloats.clear()
        writtenFloat4s.clear()
        AvatarSilhouetteBindingLogic.applySilhouetteParams(
            hasParameter = { name -> name == AvatarSilhouetteBindingLogic.PARAM_REVEAL_HEIGHT },
            revealHeight = 25.0f,
            lightweightMode = true,
            normalOffset = 0.005f,
            pulsePhase = 0.5f,
            setFloat = { name, value -> writtenFloats[name] = value },
            setFloat4 = { name, r, g, b, a -> writtenFloat4s[name] = listOf(r, g, b, a) },
        )
        assertEquals(setOf(AvatarSilhouetteBindingLogic.PARAM_REVEAL_HEIGHT), writtenFloats.keys)
        assertTrue(writtenFloat4s.isEmpty())
    }

    @Test
    fun `GLES AVATAR_SILHOUETTE shader pair is deferred and provides valid ES 3 and ES 2 shaders`() {
        assertTrue(GlesShaderProgramId.AVATAR_SILHOUETTE in GlesShaderLibrary.DEFERRED_PROGRAMS)
        assertFalse(GlesShaderProgramId.AVATAR_SILHOUETTE in GlesShaderLibrary.CORE_PROGRAMS)

        val requiredUniforms = GlesShaderCatalogTestFixtures.requiredUniforms(GlesShaderProgramId.AVATAR_SILHOUETTE)
        val requiredEs3Uniforms = GlesShaderCatalogTestFixtures.requiredEs3Uniforms(GlesShaderProgramId.AVATAR_SILHOUETTE)
        val requiredAttributes = GlesShaderCatalog.requiredAttributes(GlesShaderProgramId.AVATAR_SILHOUETTE)
        assertTrue("requiredUniforms must contain uRevealParams", "uRevealParams" in requiredUniforms)
        assertTrue("requiredUniforms must contain uSilhouetteParams", "uSilhouetteParams" in requiredUniforms)
        assertTrue("requiredEs3Uniforms must contain uLinearOutput", "uLinearOutput" in requiredEs3Uniforms)
        assertTrue(
            "requiredAttributes must contain aPosition, aNormal, aJoints, aWeights",
            "aPosition" in requiredAttributes &&
                "aNormal" in requiredAttributes &&
                "aJoints" in requiredAttributes &&
                "aWeights" in requiredAttributes,
        )

        for (useEs3 in listOf(true, false)) {
            val pair = GlesShaderCatalog.shaderPair(GlesShaderProgramId.AVATAR_SILHOUETTE, useEs3 = useEs3)
            val label = "AVATAR_SILHOUETTE (${pair.glslVersionLabel})"
            assertTrue("$label VS must support GPU skinning via uBones and uRevealParams.w", "uBones" in pair.vertexSource && "uRevealParams.w" in pair.vertexSource)
            assertTrue("$label VS must apply normal offset via uRevealParams.z", "uRevealParams.z" in pair.vertexSource)
            assertTrue("$label FS must clip below uRevealParams.x", "uRevealParams.x" in pair.fragmentSource && "discard" in pair.fragmentSource)
            assertTrue("$label FS must support lightweight fallback via uSilhouetteParams.z", "uSilhouetteParams.z" in pair.fragmentSource)
            assertTrue("$label FS must compute Fresnel rim from uCameraPos and uSilhouetteParams.x", "uCameraPos" in pair.fragmentSource && "uSilhouetteParams.x" in pair.fragmentSource)
            if (useEs3) {
                assertTrue("$label FS must declare uLinearOutput", "uniform float uLinearOutput;" in pair.fragmentSource)
                assertTrue("$label FS must decode uFillColor.rgb via srgbToLinear", "srgbToLinear(uFillColor.rgb)" in pair.fragmentSource)
                assertTrue("$label FS must decode uSilhouetteColor.rgb via srgbToLinear", "srgbToLinear(uSilhouetteColor.rgb)" in pair.fragmentSource)
            } else {
                assertFalse("$label FS must omit uLinearOutput on ES 2.0", "uLinearOutput" in pair.fragmentSource)
                assertFalse("$label FS must omit srgbToLinear on ES 2.0", "srgbToLinear(" in pair.fragmentSource)
            }
        }
    }

    @Test
    fun `GlesDrawListPlanner routes silhouette draw items to AVATAR_SILHOUETTE program`() {
        val silhouetteItem = GlesDrawItem(
            localId = 1L,
            mesh = 1,
            modelMatrix = FloatArray(16),
            textureGlId = 0,
            colorR = 1f,
            colorG = 1f,
            colorB = 1f,
            colorA = 0.9f,
            isTransparent = true,
            isRigged = true,
            faceIndex = 0,
            isSilhouette = true,
            silhouetteRevealHeight = 24.5f,
            silhouetteLightweight = false,
            silhouetteNormalOffset = 0.005f,
        )

        assertEquals(
            GlesShaderProgramId.AVATAR_SILHOUETTE,
            GlesDrawListPlanner.resolveProgramId(silhouetteItem),
        )
        assertEquals(
            "gles_avatar_silhouette",
            GlesDrawListPlanner.resolveShaderPathLabel(silhouetteItem),
        )
    }
}
