package app.linkpoint.viewer.world

import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesLightSceneEntry
import app.linkpoint.viewer.world.gles.GlesProjectorTextureHandle
import app.linkpoint.viewer.world.gles.GlesProjectorUniformBuffers
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.resolveGlesLightsAndProjectors
import app.linkpoint.viewer.world.gles.resolveGlesProjectorBudget
import app.linkpoint.viewer.world.shared.ResolvedEffectsBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Unit tests for OpenGL ES procedural reflection IBL, matte non-PBR prim diffuse shading,
 * terrain local point-light evaluation, and bounded SpotProjector extraction/budgeting.
 */
class GlesLightingAndProjectorTest {
    private fun effectsBudget(
        maxGlesLocalLights: Int = 8,
        maxLightRangeMeters: Float = 64f,
        allowProjectorPrefetch: Boolean = true,
    ): ResolvedEffectsBudget = ResolvedEffectsBudget(
        maxFilamentLocalLights = 16,
        maxGlesLocalLights = maxGlesLocalLights,
        maxLightRangeMeters = maxLightRangeMeters,
        allowProjectorPrefetch = allowProjectorPrefetch,
        maxParticles = 512,
        particleStepDivisor = 1,
        maxWeatherDrops = 128,
        allowWeather = true,
        allowWeatherShelterQuery = true,
        weatherShelterCheckIntervalNs = 350_000_000L,
    )

    private fun lightEntry(
        localId: Long,
        position: Vec3,
        radius: Float = 10f,
        intensity: Float = 1f,
        lightImage: LightImageParams? = null,
        rotation: Quat = Quat.IDENTITY,
        scale: Vec3 = Vec3(0.5f, 0.5f, 0.5f),
    ): GlesLightSceneEntry = GlesLightSceneEntry(
        localId = localId,
        position = position,
        rotation = rotation,
        scale = scale,
        light = LightParams(
            colorR = 1f,
            colorG = 0.9f,
            colorB = 0.8f,
            radius = radius,
            falloff = 0.5f,
            cutoff = 0f,
            intensity = intensity,
        ),
        lightImage = lightImage,
    )

    @Test
    fun terrainShaderDeclaresAndEvaluatesLocalPointLightsInEs3AndEs2() {
        val es3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = true)
        val es2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = false)

        // ES 3.0 uses FrameUniforms UBO for local point lights + ES 3.0 spotlight projectors.
        assertTrue("ES3 TERRAIN VS must declare FrameUniforms", es3.vertexSource.contains("layout(std140) uniform FrameUniforms"))
        assertTrue("ES3 TERRAIN FS must declare FrameUniforms", es3.fragmentSource.contains("layout(std140) uniform FrameUniforms"))
        assertTrue("ES3 TERRAIN FS must loop over uLightCount", es3.fragmentSource.contains("if (i >= uLightCount) break;"))
        assertTrue("ES3 TERRAIN FS must evaluate uLightPosRange", es3.fragmentSource.contains("uLightPosRange[i].xyz - vWorldPos"))
        assertTrue("ES3 TERRAIN FS must accumulate uLightColorInt", es3.fragmentSource.contains("accum += uLightColorInt[i].rgb"))
        assertTrue("ES3 TERRAIN FS must evaluate ES3 spot projectors", es3.fragmentSource.contains("evalSpotProjectorsDiffuse(vWorldPos, n, albedoLin)"))

        // ES 2.0 declares standalone point-light uniform arrays and evaluates them without FrameUniforms or projectors.
        assertTrue("ES2 TERRAIN FS must declare uLightCount", es2.fragmentSource.contains("uniform int uLightCount;"))
        assertTrue(
            "ES2 TERRAIN FS must declare uLightPosRange",
            es2.fragmentSource.contains("uniform HIGHP vec4 uLightPosRange[${GlesShaderCatalog.MAX_POINT_LIGHTS}];"),
        )
        assertTrue(
            "ES2 TERRAIN FS must declare uLightColorInt",
            es2.fragmentSource.contains("uniform vec4 uLightColorInt[${GlesShaderCatalog.MAX_POINT_LIGHTS}];"),
        )
        assertTrue("ES2 TERRAIN FS must loop over uLightCount", es2.fragmentSource.contains("if (i >= uLightCount) break;"))
        assertTrue("ES2 TERRAIN FS must accumulate uLightColorInt", es2.fragmentSource.contains("accum += uLightColorInt[i].rgb"))
        assertFalse("ES2 TERRAIN FS must not declare uProjCount", es2.fragmentSource.contains("uProjCount"))
        assertFalse("ES2 TERRAIN FS must not use textureLod", es2.fragmentSource.contains("textureLod("))
    }

    @Test
    fun es3PbrEnvSpecUsesReflectionVectorProceduralIbl() {
        for (id in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es3Fs = GlesShaderCatalog.shaderPair(id, useEs3 = true).fragmentSource
            assertTrue("${id.name} ES3 PBR must compute reflection vector", es3Fs.contains("vec3 reflDir = reflect(-viewDir, n);"))
            assertTrue("${id.name} ES3 PBR must blend sky horizon and zenith", es3Fs.contains("vec3 sharpEnv = mix(skyHorizon, skyZenith, skyT);"))
            assertTrue("${id.name} ES3 PBR must include ground bounce", es3Fs.contains("groundBounce"))
            assertTrue("${id.name} ES3 PBR must include roughness-attenuated sun sheen", es3Fs.contains("vec3 sunSheen = uLightColor *"))
            assertTrue("${id.name} ES3 PBR must blur reflection env with roughness", es3Fs.contains("vec3 envColor = mix(sharpEnv, roughEnv, roughness * roughness) + sunSheen;"))
            assertFalse(
                "${id.name} ES3 PBR must not use flat constant envSpec",
                es3Fs.contains("vec3 envSpec = Fenv * mix(uAmbientColor, fogLin, 0.45) * (1.0 - roughness * 0.7) * ao;"),
            )
            assertTrue("${id.name} ES3 PBR must evaluate spot projectors", es3Fs.contains("evalSpotProjectorsPbr("))
        }
    }

    @Test
    fun nonPbrMatteBranchesOmitHardcodedSpecularAndFresnelRimInEs2AndEs3() {
        for (id in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es2Fs = GlesShaderCatalog.shaderPair(id, useEs3 = false).fragmentSource
            assertFalse("${id.name} ES2 matte prim must not compute hardcoded halfVec", es2Fs.contains("vec3 halfVec = normalize(lDir + viewDir);"))
            assertFalse("${id.name} ES2 matte prim must not compute hardcoded Blinn-Phong spec", es2Fs.contains("pow(max(dot(n, halfVec), 0.0), 48.0)"))
            assertFalse("${id.name} ES2 matte prim must not compute hardcoded Fresnel rim", es2Fs.contains("pow(1.0 - max(dot(n, viewDir), 0.0), 3.0) * 0.11"))
            assertTrue("${id.name} ES2 matte prim must shade strictly diffuse", es2Fs.contains("vec3 shaded = base.rgb * accum;"))

            val es3Fs = GlesShaderCatalog.shaderPair(id, useEs3 = true).fragmentSource
            assertFalse("${id.name} ES3 matte prim must not compute hardcoded halfVec", es3Fs.contains("vec3 halfVec = normalize(lDir + viewDir);"))
            assertFalse("${id.name} ES3 matte prim must not compute hardcoded Blinn-Phong spec", es3Fs.contains("pow(max(dot(n, halfVec), 0.0), 48.0)"))
            assertFalse("${id.name} ES3 matte prim must not compute hardcoded Fresnel rim", es3Fs.contains("pow(1.0 - max(dot(n, viewDir), 0.0), 3.0) * 0.11"))
            assertTrue(
                "${id.name} ES3 matte prim must shade diffuse plus ES3 projectors",
                es3Fs.contains("vec3 shaded = base.rgb * accum + evalSpotProjectorsDiffuse(vWorldPos, n, base.rgb);"),
            )
        }
    }

    @Test
    fun syncLightsExtractsAndBudgetsSpotProjectorsAndFallsBackCleanly() {
        val eye = Vec3(0f, 0f, 0f)
        val tex1 = UUID(1L, 1L)
        val tex2 = UUID(2L, 2L)
        val tex3 = UUID(3L, 3L)
        val texPending = UUID(4L, 4L)

        val entries = listOf(
            lightEntry(10L, Vec3(4f, 0f, 0f), lightImage = LightImageParams(texture = tex1, fov = 1.2f, focus = 1.5f, ambiance = 0.2f)),
            lightEntry(20L, Vec3(8f, 0f, 0f), lightImage = LightImageParams(texture = tex2, fov = 1.0f, focus = 0.5f, ambiance = 0.1f)),
            lightEntry(30L, Vec3(12f, 0f, 0f), lightImage = LightImageParams(texture = tex3, fov = 0.9f, focus = 0.0f, ambiance = 0.0f)),
            lightEntry(40L, Vec3(2f, 0f, 0f), lightImage = LightImageParams(texture = texPending, fov = 1.1f, focus = 0.0f, ambiance = 0.0f)),
            lightEntry(50L, Vec3(6f, 0f, 0f), lightImage = null),
        )
        val resident = mapOf(
            tex1 to GlesProjectorTextureHandle(glId = 101, width = 256, flipY = true),
            tex2 to GlesProjectorTextureHandle(glId = 102, width = 512, flipY = false),
            tex3 to GlesProjectorTextureHandle(glId = 103, width = 128, flipY = false),
        )

        // ES 3.0 with full budget: selects up to 2 nearest resident projectors (10 and 20), queues pending texPending for prefetch,
        // excludes active projectors from pointLights, and keeps pending (40), overflow (30), and plain point (50) in pointLights.
        val es3Resolved = resolveGlesLightsAndProjectors(
            entries = entries,
            eye = eye,
            effectsBudget = effectsBudget(maxGlesLocalLights = 8, allowProjectorPrefetch = true),
            isEs3 = true,
            resolveTexture = { resident[it] },
        )
        assertEquals(2, es3Resolved.projectors.size)
        assertEquals(10L, es3Resolved.projectors[0].projector.localId)
        assertEquals(101, es3Resolved.projectors[0].textureGlId)
        assertTrue(es3Resolved.projectors[0].flipY)
        assertEquals(8f, es3Resolved.projectors[0].projector.projLod, 1e-5f)
        assertEquals(20L, es3Resolved.projectors[1].projector.localId)
        assertEquals(102, es3Resolved.projectors[1].textureGlId)
        assertFalse(es3Resolved.projectors[1].flipY)
        assertEquals(9f, es3Resolved.projectors[1].projector.projLod, 1e-5f)
        assertEquals(listOf(texPending), es3Resolved.prefetchTextureIds)
        // Non-resident (40), 3rd over-budget spotlight (30), and plain point light (50) remain as point lights without blanking.
        assertEquals(3, es3Resolved.pointLights.size)

        // Verify uniform buffer packing for the 2 active projectors.
        val buffers = GlesProjectorUniformBuffers()
        buffers.pack(es3Resolved.projectors)
        assertEquals(2, buffers.activeCount)
        assertEquals(es3Resolved.projectors[0].projector.center.x, buffers.centerSize[0], 1e-5f)
        assertEquals(es3Resolved.projectors[0].projector.size, buffers.centerSize[3], 1e-5f)
        assertEquals(1f, buffers.focusAmbLodFlip[3], 1e-5f)
        assertEquals(0f, buffers.focusAmbLodFlip[7], 1e-5f)

        // Low local-light budget caps projectors to 1.
        assertEquals(1, resolveGlesProjectorBudget(effectsBudget(maxGlesLocalLights = 2), isEs3 = true))
        val lowBudgetResolved = resolveGlesLightsAndProjectors(
            entries = entries,
            eye = eye,
            effectsBudget = effectsBudget(maxGlesLocalLights = 2, allowProjectorPrefetch = true),
            isEs3 = true,
            resolveTexture = { resident[it] },
        )
        assertEquals(1, lowBudgetResolved.projectors.size)
        assertEquals(10L, lowBudgetResolved.projectors[0].projector.localId)

        // Disabled projector prefetch caps projectors to 0 and falls back to point lights.
        assertEquals(0, resolveGlesProjectorBudget(effectsBudget(allowProjectorPrefetch = false), isEs3 = true))

        // ES 2.0 disables projectors cleanly and keeps all lights as point lights without blanking.
        assertEquals(0, resolveGlesProjectorBudget(effectsBudget(), isEs3 = false))
        val es2Resolved = resolveGlesLightsAndProjectors(
            entries = entries,
            eye = eye,
            effectsBudget = effectsBudget(maxGlesLocalLights = 8, allowProjectorPrefetch = true),
            isEs3 = false,
            resolveTexture = { resident[it] },
        )
        assertTrue(es2Resolved.projectors.isEmpty())
        assertTrue(es2Resolved.prefetchTextureIds.isEmpty())
        assertEquals(5, es2Resolved.pointLights.size)
    }
}
