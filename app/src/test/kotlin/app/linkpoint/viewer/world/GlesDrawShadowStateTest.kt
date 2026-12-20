package app.linkpoint.viewer.world

import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawShadowState
import app.linkpoint.viewer.world.gles.GlesProgram
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.buildGlesSunShadowLightView
import app.linkpoint.viewer.world.gles.isTerrainChunkInGlesSunShadowVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin unit tests and 1,500-item mixed draw-list regression benchmark for
 * [GlesProgram] cached uniform/attribute locations and [GlesDrawShadowState].
 */
class GlesDrawShadowStateTest {
    @Test
    fun programCachesAllPerDrawUniformsAndAttributesWithoutEgl() {
        val uniformNames =
            listOf(
                "uBones",
                "uPbrParams",
                "uPbrMapFlags",
                "uPbrMapFlipY",
                "uNormalScale",
                "uOcclusionStrength",
                "uKhrBaseXform",
                "uKhrBaseRot",
                "uKhrNormalXform",
                "uKhrNormalRot",
                "uKhrMrXform",
                "uKhrMrRot",
                "uKhrEmissiveXform",
                "uKhrEmissiveRot",
                "uEmissiveFactor",
                "uEmissiveMask",
                "uLegacyNormalUv",
                "uLegacySpecularMode",
                "uSpecColor",
                "uSpecExp",
                "uEnvIntensity",
                "uModel",
                "uColor",
                "uUvTransform",
                "uUvRot",
                "uTexFlipY",
                "uColorTexLinear",
                "uAlphaCutoff",
                "uGlow",
                "uFullbright",
                "uOrthoProj",
                "uTex",
                "uSilhouetteColor",
                "uFillColor",
                "uSilhouetteParams",
                "uRevealParams",
            )
        val attribNames = listOf("aPosition", "aNormal", "aUv", "aJoints", "aWeights")

        val uniformMap = uniformNames.withIndex().associate { (i, name) -> name to (i + 1) }
        val attribMap = attribNames.withIndex().associate { (i, name) -> name to (100 + i) }
        val queriedUniforms = ArrayList<String>()
        val queriedAttribs = ArrayList<String>()

        val prog =
            GlesProgram(
                id = GlesShaderProgramId.PRIM_LIT,
                handle = 0,
                glslVersionLabel = "glsl_300_es",
                maxBones = GlesShaderCatalog.MAX_GPU_BONES_ES3,
                usesFrameUbo = true,
                usesBoneUbo = false,
            )

        // Constructor must not touch GLES20 and defaults every cached location to -1.
        assertEquals(-1, prog.uModelLoc)
        assertEquals(-1, prog.aPositionLoc)

        prog.resolveDrawLocations(
            uniformLookup = { name ->
                queriedUniforms += name
                uniformMap[name] ?: -1
            },
            attribLookup = { name ->
                queriedAttribs += name
                attribMap[name] ?: -1
            },
        )

        assertEquals(uniformNames, queriedUniforms)
        assertEquals(attribNames, queriedAttribs)
        assertEquals(1, prog.uBonesLoc)
        assertEquals(2, prog.uPbrParamsLoc)
        assertEquals(3, prog.uPbrMapFlagsLoc)
        assertEquals(4, prog.uPbrMapFlipYLoc)
        assertEquals(5, prog.uNormalScaleLoc)
        assertEquals(6, prog.uOcclusionStrengthLoc)
        assertEquals(7, prog.uKhrBaseXformLoc)
        assertEquals(8, prog.uKhrBaseRotLoc)
        assertEquals(9, prog.uKhrNormalXformLoc)
        assertEquals(10, prog.uKhrNormalRotLoc)
        assertEquals(11, prog.uKhrMrXformLoc)
        assertEquals(12, prog.uKhrMrRotLoc)
        assertEquals(13, prog.uKhrEmissiveXformLoc)
        assertEquals(14, prog.uKhrEmissiveRotLoc)
        assertEquals(15, prog.uEmissiveFactorLoc)
        assertEquals(16, prog.uEmissiveMaskLoc)
        assertEquals(17, prog.uLegacyNormalUvLoc)
        assertEquals(18, prog.uLegacySpecularModeLoc)
        assertEquals(19, prog.uSpecColorLoc)
        assertEquals(20, prog.uSpecExpLoc)
        assertEquals(21, prog.uEnvIntensityLoc)
        assertEquals(22, prog.uModelLoc)
        assertEquals(23, prog.uColorLoc)
        assertEquals(24, prog.uUvTransformLoc)
        assertEquals(25, prog.uUvRotLoc)
        assertEquals(26, prog.uTexFlipYLoc)
        assertEquals(27, prog.uColorTexLinearLoc)
        assertEquals(28, prog.uAlphaCutoffLoc)
        assertEquals(29, prog.uGlowLoc)
        assertEquals(30, prog.uFullbrightLoc)
        assertEquals(31, prog.uOrthoProjLoc)
        assertEquals(32, prog.uTexLoc)
        assertEquals(100, prog.aPositionLoc)
        assertEquals(101, prog.aNormalLoc)
        assertEquals(102, prog.aUvLoc)
        assertEquals(103, prog.aJointsLoc)
        assertEquals(104, prog.aWeightsLoc)

        // destroy() with handle == 0 resets all cached locations without touching GLES20.
        prog.destroy()
        assertEquals(-1, prog.uModelLoc)
        assertEquals(-1, prog.uColorTexLinearLoc)
        assertEquals(-1, prog.uPbrParamsLoc)
        assertEquals(-1, prog.uNormalScaleLoc)
        assertEquals(-1, prog.uOcclusionStrengthLoc)
        assertEquals(-1, prog.uEmissiveMaskLoc)
        assertEquals(-1, prog.uLegacyNormalUvLoc)
        assertEquals(-1, prog.uLegacySpecularModeLoc)
        assertEquals(-1, prog.uSpecColorLoc)
        assertEquals(-1, prog.uSpecExpLoc)
        assertEquals(-1, prog.uEnvIntensityLoc)
        assertEquals(-1, prog.uOrthoProjLoc)
        assertEquals(-1, prog.uTexLoc)
        assertEquals(-1, prog.aPositionLoc)
        assertEquals(-1, prog.aWeightsLoc)
    }

    @Test
    fun shadowStateSkipsUnchangedUniformsAndReuploadsOnReset() {
        val state = GlesDrawShadowState()
        val model = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
        val bones = FloatArray(32) { 0f }

        // First upload succeeds for every uniform.
        assertTrue(state.shouldUploadBones(1, bones, 2))
        assertTrue(state.shouldUploadPbrParams(2, 0.2f, 0.7f, 1f))
        assertTrue(state.shouldUploadPbrMapFlags(3, hasNormalMap = true, hasMrMap = false, hasEmissiveMap = true))
        assertTrue(state.shouldUploadPbrMapFlipY(4, normalFlip = true, mrFlip = false, emissiveFlip = false))
        assertTrue(state.shouldUploadNormalScale(22, 0.75f))
        assertTrue(state.shouldUploadOcclusionStrength(23, 0.5f))
        assertTrue(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_BASE, 5, 0.1f, 0.2f, 2f, 2f))
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_BASE, 6, 0.5f))
        assertTrue(state.shouldUploadEmissiveFactor(7, 0.3f, 0.4f, 0.5f))
        assertTrue(state.shouldUploadEmissiveMask(16, true))
        assertTrue(state.shouldUploadLegacyNormalUv(17, true))
        assertTrue(state.shouldUploadLegacySpecularMode(18, true))
        assertTrue(state.shouldUploadSpecColor(19, 0.8f, 0.6f, 0.4f))
        assertTrue(state.shouldUploadSpecExp(20, 0.5f))
        assertTrue(state.shouldUploadEnvIntensity(21, 0.25f))
        assertTrue(state.shouldUploadModel(8, model))
        assertTrue(state.shouldUploadColor(9, 1f, 0.9f, 0.8f, 1f))
        assertTrue(state.shouldUploadUvTransform(10, 1f, 1f, 0f, 0f))
        assertTrue(state.shouldUploadUvRot(11, 1f, 0f))
        assertTrue(state.shouldUploadTexFlipY(12, true))
        assertTrue(state.shouldUploadAlphaCutoff(13, 0.5f))
        assertTrue(state.shouldUploadGlow(14, 0.25f))
        assertTrue(state.shouldUploadFullbright(15, true))

        // Identical consecutive draw skips every uniform.
        assertFalse(state.shouldUploadBones(1, bones, 2))
        assertFalse(state.shouldUploadPbrParams(2, 0.2f, 0.7f, 1f))
        assertFalse(state.shouldUploadPbrMapFlags(3, hasNormalMap = true, hasMrMap = false, hasEmissiveMap = true))
        assertFalse(state.shouldUploadPbrMapFlipY(4, normalFlip = true, mrFlip = false, emissiveFlip = false))
        assertFalse(state.shouldUploadNormalScale(22, 0.75f))
        assertFalse(state.shouldUploadOcclusionStrength(23, 0.5f))
        assertFalse(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_BASE, 5, 0.1f, 0.2f, 2f, 2f))
        assertFalse(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_BASE, 6, 0.5f))
        assertFalse(state.shouldUploadEmissiveFactor(7, 0.3f, 0.4f, 0.5f))
        assertFalse(state.shouldUploadEmissiveMask(16, true))
        assertFalse(state.shouldUploadLegacyNormalUv(17, true))
        assertFalse(state.shouldUploadLegacySpecularMode(18, true))
        assertFalse(state.shouldUploadSpecColor(19, 0.8f, 0.6f, 0.4f))
        assertFalse(state.shouldUploadSpecExp(20, 0.5f))
        assertFalse(state.shouldUploadEnvIntensity(21, 0.25f))
        assertFalse(state.shouldUploadModel(8, model))
        assertFalse(state.shouldUploadColor(9, 1f, 0.9f, 0.8f, 1f))
        assertFalse(state.shouldUploadUvTransform(10, 1f, 1f, 0f, 0f))
        assertFalse(state.shouldUploadUvRot(11, 1f, 0f))
        assertFalse(state.shouldUploadTexFlipY(12, true))
        assertFalse(state.shouldUploadAlphaCutoff(13, 0.5f))
        assertFalse(state.shouldUploadGlow(14, 0.25f))
        assertFalse(state.shouldUploadFullbright(15, true))

        // reset() (program switch or new pass) forces re-upload of every uniform.
        state.reset()
        assertTrue(state.shouldUploadBones(1, bones, 2))
        assertTrue(state.shouldUploadPbrParams(2, 0.2f, 0.7f, 1f))
        assertTrue(state.shouldUploadPbrMapFlags(3, hasNormalMap = true, hasMrMap = false, hasEmissiveMap = true))
        assertTrue(state.shouldUploadPbrMapFlipY(4, normalFlip = true, mrFlip = false, emissiveFlip = false))
        assertTrue(state.shouldUploadNormalScale(22, 0.75f))
        assertTrue(state.shouldUploadOcclusionStrength(23, 0.5f))
        assertTrue(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_BASE, 5, 0.1f, 0.2f, 2f, 2f))
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_BASE, 6, 0.5f))
        assertTrue(state.shouldUploadEmissiveFactor(7, 0.3f, 0.4f, 0.5f))
        assertTrue(state.shouldUploadEmissiveMask(16, true))
        assertTrue(state.shouldUploadLegacyNormalUv(17, true))
        assertTrue(state.shouldUploadLegacySpecularMode(18, true))
        assertTrue(state.shouldUploadSpecColor(19, 0.8f, 0.6f, 0.4f))
        assertTrue(state.shouldUploadSpecExp(20, 0.5f))
        assertTrue(state.shouldUploadEnvIntensity(21, 0.25f))
        assertTrue(state.shouldUploadModel(8, model))
        assertTrue(state.shouldUploadColor(9, 1f, 0.9f, 0.8f, 1f))
        assertTrue(state.shouldUploadUvTransform(10, 1f, 1f, 0f, 0f))
        assertTrue(state.shouldUploadUvRot(11, 1f, 0f))
        assertTrue(state.shouldUploadTexFlipY(12, true))
        assertTrue(state.shouldUploadAlphaCutoff(13, 0.5f))
        assertTrue(state.shouldUploadGlow(14, 0.25f))
        assertTrue(state.shouldUploadFullbright(15, true))
    }

    @Test
    fun khrTransformTreatsNullAndIdentityEquivalentlyAndReuploadsNaN() {
        val state = GlesDrawShadowState()
        val identity = TextureTransform(offsetU = 0f, offsetV = 0f, scaleU = 1f, scaleV = 1f, rotation = 0f)
        val nonIdentity = TextureTransform(offsetU = 0.25f, offsetV = 0f, scaleU = 2f, scaleV = 1f, rotation = 0.75f)

        // Upload null KHR transform (resolved to identity: 0, 0, 1, 1 and rot 0).
        val nullKhr: TextureTransform? = null
        assertTrue(
            state.shouldUploadKhrXform(
                GlesDrawShadowState.KHR_SLOT_NORMAL,
                10,
                nullKhr?.offsetU ?: 0f,
                nullKhr?.offsetV ?: 0f,
                nullKhr?.scaleU ?: 1f,
                nullKhr?.scaleV ?: 1f,
            ),
        )
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_NORMAL, 11, nullKhr?.rotation ?: 0f))

        // Explicit identity TextureTransform matches cached null-resolved identity -> skipped.
        assertFalse(
            state.shouldUploadKhrXform(
                GlesDrawShadowState.KHR_SLOT_NORMAL,
                10,
                identity.offsetU,
                identity.offsetV,
                identity.scaleU,
                identity.scaleV,
            ),
        )
        assertFalse(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_NORMAL, 11, identity.rotation))

        // Non-identity triggers upload; subsequent null triggers re-upload back to identity.
        assertTrue(
            state.shouldUploadKhrXform(
                GlesDrawShadowState.KHR_SLOT_NORMAL,
                10,
                nonIdentity.offsetU,
                nonIdentity.offsetV,
                nonIdentity.scaleU,
                nonIdentity.scaleV,
            ),
        )
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_NORMAL, 11, nonIdentity.rotation))
        assertTrue(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_NORMAL, 10, 0f, 0f, 1f, 1f))
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_NORMAL, 11, 0f))

        // Float.NaN != Float.NaN safely forces re-upload instead of skipping.
        assertTrue(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_NORMAL, 10, Float.NaN, 0f, 1f, 1f))
        assertTrue(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_NORMAL, 10, Float.NaN, 0f, 1f, 1f))
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_NORMAL, 11, Float.NaN))
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_NORMAL, 11, Float.NaN))
        assertTrue(state.shouldUploadGlow(20, Float.NaN))
        assertTrue(state.shouldUploadGlow(20, Float.NaN))
    }

    @Test
    fun negativeLocationsSkipWithoutMutatingShadowState() {
        val state = GlesDrawShadowState()
        val model = FloatArray(16)

        // Absent uniforms (loc < 0, e.g. ES 2.0 fallback) must return false and not poison state.
        assertFalse(state.shouldUploadPbrParams(-1, 0f, 0.85f, 0f))
        assertFalse(state.shouldUploadPbrMapFlags(-1, false, false, false))
        assertFalse(state.shouldUploadPbrMapFlipY(-1, false, false, false))
        assertFalse(state.shouldUploadNormalScale(-1, 1f))
        assertFalse(state.shouldUploadOcclusionStrength(-1, 0f))
        assertFalse(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_BASE, -1, 0f, 0f, 1f, 1f))
        assertFalse(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_BASE, -1, 0f))
        assertFalse(state.shouldUploadEmissiveFactor(-1, 0f, 0f, 0f))
        assertFalse(state.shouldUploadEmissiveMask(-1, true))
        assertFalse(state.shouldUploadLegacyNormalUv(-1, true))
        assertFalse(state.shouldUploadLegacySpecularMode(-1, true))
        assertFalse(state.shouldUploadSpecColor(-1, 1f, 1f, 1f))
        assertFalse(state.shouldUploadSpecExp(-1, 0.2f))
        assertFalse(state.shouldUploadEnvIntensity(-1, 0.3f))
        assertFalse(state.shouldUploadModel(-1, model))
        assertFalse(state.shouldUploadColor(-1, 1f, 1f, 1f, 1f))
        assertFalse(state.shouldUploadUvTransform(-1, 1f, 1f, 0f, 0f))
        assertFalse(state.shouldUploadUvRot(-1, 1f, 0f))
        assertFalse(state.shouldUploadTexFlipY(-1, false))
        assertFalse(state.shouldUploadAlphaCutoff(-1, 0f))
        assertFalse(state.shouldUploadGlow(-1, 0f))
        assertFalse(state.shouldUploadFullbright(-1, false))

        // When a valid location is later supplied with the exact same values, it must upload.
        assertTrue(state.shouldUploadPbrParams(1, 0f, 0.85f, 0f))
        assertTrue(state.shouldUploadPbrMapFlags(2, false, false, false))
        assertTrue(state.shouldUploadPbrMapFlipY(3, false, false, false))
        assertTrue(state.shouldUploadNormalScale(21, 1f))
        assertTrue(state.shouldUploadOcclusionStrength(22, 0f))
        assertTrue(state.shouldUploadKhrXform(GlesDrawShadowState.KHR_SLOT_BASE, 4, 0f, 0f, 1f, 1f))
        assertTrue(state.shouldUploadKhrRot(GlesDrawShadowState.KHR_SLOT_BASE, 5, 0f))
        assertTrue(state.shouldUploadEmissiveFactor(6, 0f, 0f, 0f))
        assertTrue(state.shouldUploadEmissiveMask(15, true))
        assertTrue(state.shouldUploadLegacyNormalUv(16, true))
        assertTrue(state.shouldUploadLegacySpecularMode(17, true))
        assertTrue(state.shouldUploadSpecColor(18, 1f, 1f, 1f))
        assertTrue(state.shouldUploadSpecExp(19, 0.2f))
        assertTrue(state.shouldUploadEnvIntensity(20, 0.3f))
        assertTrue(state.shouldUploadModel(7, model))
        assertTrue(state.shouldUploadColor(8, 1f, 1f, 1f, 1f))
        assertTrue(state.shouldUploadUvTransform(9, 1f, 1f, 0f, 0f))
        assertTrue(state.shouldUploadUvRot(10, 1f, 0f))
        assertTrue(state.shouldUploadTexFlipY(11, false))
        assertTrue(state.shouldUploadAlphaCutoff(12, 0f))
        assertTrue(state.shouldUploadGlow(13, 0f))
        assertTrue(state.shouldUploadFullbright(14, false))
    }

    @Test
    fun tracksActiveTextureUnitAndRestoresTextureUnit0() {
        val state = GlesDrawShadowState()
        state.beginPass()

        // Untouched pass does not need restoration.
        assertEquals(-1, state.activeTextureUnit)
        assertFalse(state.shouldRestoreTextureUnit0())

        // First activation of unit 0 runs; repeated unit 0 is skipped.
        assertTrue(state.shouldActivateTextureUnit(0))
        assertFalse(state.shouldActivateTextureUnit(0))
        assertFalse(state.shouldRestoreTextureUnit0())

        // Program-switch reset() preserves context-wide activeTextureUnit.
        state.reset()
        assertFalse(state.shouldActivateTextureUnit(0))

        // Switching to unit 1, 2, 3 tracks active unit and requires restoration to unit 0 at pass exit.
        assertTrue(state.shouldActivateTextureUnit(1))
        assertFalse(state.shouldActivateTextureUnit(1))
        assertTrue(state.shouldActivateTextureUnit(2))
        assertTrue(state.shouldActivateTextureUnit(3))
        assertTrue(state.shouldRestoreTextureUnit0())
        assertEquals(0, state.activeTextureUnit)
        assertFalse(state.shouldRestoreTextureUnit0())

        // New pass resets activeTextureUnit back to unknown (-1).
        state.beginPass()
        assertEquals(-1, state.activeTextureUnit)
        assertTrue(state.shouldActivateTextureUnit(0))
    }

    @Test
    fun benchmarkMixed1500ItemDrawListCutsRedundantJniCallsByOver76Percent() {
        val items = buildMixedDrawList(totalCount = 1500, pbrFractionDenominator = 10)
        val prog =
            GlesProgram(
                id = GlesShaderProgramId.PRIM_LIT,
                handle = 0,
                glslVersionLabel = "glsl_300_es",
                maxBones = GlesShaderCatalog.MAX_GPU_BONES_ES3,
                usesFrameUbo = true,
                usesBoneUbo = false,
            )
        val uniformLocations =
            hashMapOf(
                "uBones" to -1,
                "uPbrParams" to 1,
                "uPbrMapFlags" to 2,
                "uPbrMapFlipY" to 3,
                "uKhrBaseXform" to 4,
                "uKhrBaseRot" to 5,
                "uKhrNormalXform" to 6,
                "uKhrNormalRot" to 7,
                "uKhrMrXform" to 8,
                "uKhrMrRot" to 9,
                "uKhrEmissiveXform" to 10,
                "uKhrEmissiveRot" to 11,
                "uEmissiveFactor" to 12,
                "uModel" to 13,
                "uColor" to 14,
                "uUvTransform" to 15,
                "uUvRot" to 16,
                "uTexFlipY" to 17,
                "uAlphaCutoff" to 18,
                "uGlow" to 19,
                "uFullbright" to 20,
            )
        prog.resolveDrawLocations(
            uniformLookup = { name -> uniformLocations[name] ?: -1 },
            attribLookup = { 0 },
        )

        val baseline = runBaselineDrawLoop(items, uniformLocations)
        val shadowState = GlesDrawShadowState()
        val optimized = runOptimizedDrawLoop(items, prog, shadowState)

        val baselineTotalJni = baseline.uniformUploads + baseline.activeTextureCalls
        val optimizedTotalJni = optimized.uniformUploads + optimized.activeTextureCalls
        val reductionPct = (1.0 - optimizedTotalJni.toDouble() / baselineTotalJni.toDouble()) * 100.0

        val reductionFormatted = String.format(Locale.US, "%.2f", reductionPct)
        println(
            "GlesDrawShadowStateTest 1500-item draw-loop metrics: " +
                "baseline(mapLookups=${baseline.mapLookups}, uniforms=${baseline.uniformUploads}, " +
                "activeTex=${baseline.activeTextureCalls}, totalJni=$baselineTotalJni) vs " +
                "optimized(mapLookups=${optimized.mapLookups}, uniforms=${optimized.uniformUploads}, " +
                "activeTex=${optimized.activeTextureCalls}, totalJni=$optimizedTotalJni) " +
                "-> reduction=$reductionFormatted%",
        )

        // Regression assertions: zero per-draw map lookups, >76% JNI call reduction, GL_TEXTURE0 restored.
        assertEquals("Baseline expects 20 map lookups per ES 3.0 lit draw", 1500 * 20, baseline.mapLookups)
        assertEquals("Optimized draw loop must perform zero per-draw HashMap lookups", 0, optimized.mapLookups)
        assertTrue(
            "Expected >76% reduction in draw-loop JNI calls, got $reductionFormatted% " +
                "(baseline=$baselineTotalJni, optimized=$optimizedTotalJni)",
            reductionPct > 76.0,
        )
        assertTrue(
            "Optimized glActiveTexture calls (${optimized.activeTextureCalls}) must be far below baseline (${baseline.activeTextureCalls})",
            optimized.activeTextureCalls < baseline.activeTextureCalls / 2,
        )
        assertEquals("GL_TEXTURE0 must be active when drawBucket exits", 0, shadowState.activeTextureUnit)

        // Consecutive identical items must trigger zero additional uniform uploads or texture activations.
        val identicalItems = List(50) { items.first() }
        val identicalRun = runOptimizedDrawLoop(identicalItems, prog, GlesDrawShadowState())
        assertEquals("Only the first of 50 identical items should upload the 20 uniforms", 20, identicalRun.uniformUploads)
    }

    @Test
    fun terrainChunkSunShadowVolumeCullsChunksOutsideShadowBoxAndRetainsIntersectingChunks() {
        val lightView = FloatArray(16)
        // Overhead sun centered on the region midpoint (128, 128, 25).
        buildGlesSunShadowLightView(
            focusX = 128f,
            focusY = 128f,
            focusZ = 25f,
            dirX = 0f,
            dirY = 0f,
            dirZ = 1f,
            shadowSize = 1024,
            outLightView = lightView,
        )
        val halfFlat = Vec3(16f, 16f, 1e-4f)

        // Chunk directly under focus is inside the +/-48m shadow volume.
        assertTrue(isTerrainChunkInGlesSunShadowVolume(Vec3(112f, 112f, 22f), halfFlat, lightView))
        assertTrue(isTerrainChunkInGlesSunShadowVolume(Vec3(144f, 144f, 22f), halfFlat, lightView))

        // Far corner chunks are completely outside the +/-48m shadow volume.
        assertFalse(isTerrainChunkInGlesSunShadowVolume(Vec3(16f, 16f, 22f), halfFlat, lightView))
        assertFalse(isTerrainChunkInGlesSunShadowVolume(Vec3(240f, 240f, 22f), halfFlat, lightView))

        var retainedCount = 0
        for (cy in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
            for (cx in 0 until TerrainChunkGrid.CHUNKS_PER_EDGE) {
                val center = Vec3(cx * 32f + 16f, cy * 32f + 16f, 22f)
                if (isTerrainChunkInGlesSunShadowVolume(center, halfFlat, lightView)) {
                    retainedCount++
                }
            }
        }
        assertTrue(
            "Expected sun shadow volume culling to retain 9..20 of 64 chunks, retained $retainedCount",
            retainedCount in 9..20,
        )

        // Grazing sun angle still retains flat chunk at focus.
        val grazingDirLen = sqrt(0.95f * 0.95f + 0.1f * 0.1f)
        buildGlesSunShadowLightView(
            focusX = 128f,
            focusY = 128f,
            focusZ = 22f,
            dirX = 0.95f / grazingDirLen,
            dirY = 0f,
            dirZ = 0.1f / grazingDirLen,
            shadowSize = 1024,
            outLightView = lightView,
        )
        assertTrue(isTerrainChunkInGlesSunShadowVolume(Vec3(112f, 112f, 22f), halfFlat, lightView))

        // Non-finite bounds and undersized lightView conservatively return true.
        assertTrue(isTerrainChunkInGlesSunShadowVolume(Vec3(Float.NaN, 128f, 22f), halfFlat, lightView))
        assertTrue(isTerrainChunkInGlesSunShadowVolume(Vec3(16f, 16f, 22f), Vec3(Float.NaN, 16f, 1f), lightView))
        assertTrue(isTerrainChunkInGlesSunShadowVolume(Vec3(16f, 16f, 22f), halfFlat, FloatArray(4)))
    }

    private data class DrawLoopMetrics(
        val mapLookups: Int,
        val uniformUploads: Int,
        val activeTextureCalls: Int,
        val sink: Float,
    )

    private fun buildMixedDrawList(
        totalCount: Int,
        pbrFractionDenominator: Int,
    ): List<GlesDrawItem<Int>> {
        val items = ArrayList<GlesDrawItem<Int>>(totalCount)
        val nonPbrCount = totalCount - (totalCount / pbrFractionDenominator)
        val sharedMatrices = Array(totalCount / 3 + 1) { idx -> FloatArray(16) { idx.toFloat() } }

        // 90% non-PBR faces (grouped by texture, 3 faces per prim sharing modelMatrix like SL prims).
        for (i in 0 until nonPbrCount) {
            val primIdx = i / 3
            val texId = 10 + (i / 25)
            items +=
                GlesDrawItem(
                    localId = primIdx.toLong(),
                    mesh = i,
                    modelMatrix = sharedMatrices[primIdx],
                    textureGlId = texId,
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isPbr = false,
                    metallic = 0f,
                    roughness = 0.85f,
                )
        }

        // 10% PBR faces with normal/MR/emissive maps and occasional KHR transforms.
        for (i in nonPbrCount until totalCount) {
            val pbrIdx = i - nonPbrCount
            val primIdx = i / 3
            val hasKhr = pbrIdx % 3 == 0
            val khr =
                if (hasKhr) {
                    TextureTransform(offsetU = 0.1f, offsetV = 0f, scaleU = 2f, scaleV = 2f, rotation = 0.25f)
                } else {
                    null
                }
            items +=
                GlesDrawItem(
                    localId = primIdx.toLong(),
                    mesh = i,
                    modelMatrix = sharedMatrices[primIdx],
                    textureGlId = 200 + (pbrIdx / 5),
                    colorR = 1f,
                    colorG = 1f,
                    colorB = 1f,
                    colorA = 1f,
                    isPbr = true,
                    metallic = if (pbrIdx % 2 == 0) 0.8f else 0.1f,
                    roughness = if (pbrIdx % 2 == 0) 0.25f else 0.6f,
                    emissiveR = if (pbrIdx % 5 == 0) 0.5f else 0f,
                    hasNormalMap = true,
                    normalTexGlId = 300 + (pbrIdx / 10),
                    hasMrMap = pbrIdx % 2 == 0,
                    mrTexGlId = if (pbrIdx % 2 == 0) 400 + (pbrIdx / 10) else 0,
                    baseKhr = khr,
                    normalKhr = khr,
                )
        }
        return items
    }

    private fun runBaselineDrawLoop(
        items: List<GlesDrawItem<Int>>,
        uniformMap: HashMap<String, Int>,
    ): DrawLoopMetrics {
        var mapLookups = 0
        var uniformUploads = 0
        var activeTextureCalls = 0
        var boundTex = -1
        var boundNormal = -1
        var boundMr = -1
        var boundEmissive = -1
        var sink = 0f
        val whiteTex = 1

        fun lookup(name: String): Int {
            mapLookups++
            return uniformMap[name] ?: -1
        }

        fun uploadKhr(xName: String, rName: String, khr: TextureTransform?) {
            if (lookup(xName) >= 0) {
                uniformUploads++
                sink += khr?.scaleU ?: 1f
            }
            if (lookup(rName) >= 0) {
                uniformUploads++
                if (khr != null && khr.rotation != 0f) {
                    sink += cos(khr.rotation) + sin(khr.rotation)
                } else {
                    sink += 1f
                }
            }
        }

        for (item in items) {
            val glTexId = if (item.textureGlId != 0) item.textureGlId else whiteTex
            if (glTexId != boundTex) {
                activeTextureCalls++
                boundTex = glTexId
            }
            val normGlId = if (item.hasNormalMap && item.normalTexGlId != 0) item.normalTexGlId else whiteTex
            if (normGlId != boundNormal) {
                activeTextureCalls++
                boundNormal = normGlId
            }
            val mrGlId = if (item.hasMrMap && item.mrTexGlId != 0) item.mrTexGlId else whiteTex
            if (mrGlId != boundMr) {
                activeTextureCalls++
                boundMr = mrGlId
            }
            val emGlId = if (item.hasEmissiveMap && item.emissiveTexGlId != 0) item.emissiveTexGlId else whiteTex
            if (emGlId != boundEmissive) {
                activeTextureCalls++
                boundEmissive = emGlId
            }
            // Baseline unconditional GL_TEXTURE0 restore on every ES 3.0 lit draw item.
            activeTextureCalls++

            if (lookup("uPbrParams") >= 0) uniformUploads++
            if (lookup("uPbrMapFlags") >= 0) uniformUploads++
            if (lookup("uPbrMapFlipY") >= 0) uniformUploads++
            uploadKhr("uKhrBaseXform", "uKhrBaseRot", item.baseKhr)
            uploadKhr("uKhrNormalXform", "uKhrNormalRot", item.normalKhr)
            uploadKhr("uKhrMrXform", "uKhrMrRot", item.mrKhr)
            uploadKhr("uKhrEmissiveXform", "uKhrEmissiveRot", item.emissiveKhr)
            if (lookup("uEmissiveFactor") >= 0) uniformUploads++
            if (lookup("uModel") >= 0) uniformUploads++
            if (lookup("uColor") >= 0) uniformUploads++
            if (lookup("uUvTransform") >= 0) uniformUploads++
            if (lookup("uUvRot") >= 0) uniformUploads++
            if (lookup("uTexFlipY") >= 0) uniformUploads++
            if (lookup("uAlphaCutoff") >= 0) uniformUploads++
            if (lookup("uGlow") >= 0) uniformUploads++
            if (lookup("uFullbright") >= 0) uniformUploads++
        }
        return DrawLoopMetrics(mapLookups, uniformUploads, activeTextureCalls, sink)
    }

    private fun runOptimizedDrawLoop(
        items: List<GlesDrawItem<Int>>,
        prog: GlesProgram,
        state: GlesDrawShadowState,
    ): DrawLoopMetrics {
        state.beginPass()
        var uniformUploads = 0
        var activeTextureCalls = 0
        var boundTex = -1
        var boundNormal = -1
        var boundMr = -1
        var boundEmissive = -1
        var sink = 0f
        val whiteTex = 1

        // Simulate initial program switch in drawBucket().
        state.reset()
        if (state.shouldActivateTextureUnit(0)) activeTextureCalls++

        fun uploadKhr(slot: Int, xLoc: Int, rLoc: Int, khr: TextureTransform?) {
            val ou = khr?.offsetU ?: 0f
            val ov = khr?.offsetV ?: 0f
            val su = khr?.scaleU ?: 1f
            val sv = khr?.scaleV ?: 1f
            if (state.shouldUploadKhrXform(slot, xLoc, ou, ov, su, sv)) {
                uniformUploads++
                sink += su
            }
            val rot = khr?.rotation ?: 0f
            if (state.shouldUploadKhrRot(slot, rLoc, rot)) {
                uniformUploads++
                sink += if (rot != 0f) cos(rot) + sin(rot) else 1f
            }
        }

        for (item in items) {
            val glTexId = if (item.textureGlId != 0) item.textureGlId else whiteTex
            if (glTexId != boundTex) {
                if (state.shouldActivateTextureUnit(0)) activeTextureCalls++
                boundTex = glTexId
            }
            val normGlId = if (item.hasNormalMap && item.normalTexGlId != 0) item.normalTexGlId else whiteTex
            if (normGlId != boundNormal) {
                if (state.shouldActivateTextureUnit(1)) activeTextureCalls++
                boundNormal = normGlId
            }
            val mrGlId = if (item.hasMrMap && item.mrTexGlId != 0) item.mrTexGlId else whiteTex
            if (mrGlId != boundMr) {
                if (state.shouldActivateTextureUnit(2)) activeTextureCalls++
                boundMr = mrGlId
            }
            val emGlId = if (item.hasEmissiveMap && item.emissiveTexGlId != 0) item.emissiveTexGlId else whiteTex
            if (emGlId != boundEmissive) {
                if (state.shouldActivateTextureUnit(3)) activeTextureCalls++
                boundEmissive = emGlId
            }

            val isPbrFlag = if (item.isPbr) 1f else 0f
            if (state.shouldUploadPbrParams(prog.uPbrParamsLoc, item.metallic, item.roughness, isPbrFlag)) {
                uniformUploads++
            }
            if (state.shouldUploadPbrMapFlags(
                    prog.uPbrMapFlagsLoc,
                    item.hasNormalMap,
                    item.hasMrMap,
                    item.hasEmissiveMap,
                )
            ) {
                uniformUploads++
            }
            val normalFlip = item.hasNormalMap && item.normalTexGlId != 0 && item.normalTexFlipY
            val mrFlip = item.hasMrMap && item.mrTexGlId != 0 && item.mrTexFlipY
            val emissiveFlip = item.hasEmissiveMap && item.emissiveTexGlId != 0 && item.emissiveTexFlipY
            if (state.shouldUploadPbrMapFlipY(prog.uPbrMapFlipYLoc, normalFlip, mrFlip, emissiveFlip)) {
                uniformUploads++
            }
            uploadKhr(GlesDrawShadowState.KHR_SLOT_BASE, prog.uKhrBaseXformLoc, prog.uKhrBaseRotLoc, item.baseKhr)
            uploadKhr(GlesDrawShadowState.KHR_SLOT_NORMAL, prog.uKhrNormalXformLoc, prog.uKhrNormalRotLoc, item.normalKhr)
            uploadKhr(GlesDrawShadowState.KHR_SLOT_MR, prog.uKhrMrXformLoc, prog.uKhrMrRotLoc, item.mrKhr)
            uploadKhr(
                GlesDrawShadowState.KHR_SLOT_EMISSIVE,
                prog.uKhrEmissiveXformLoc,
                prog.uKhrEmissiveRotLoc,
                item.emissiveKhr,
            )
            if (state.shouldUploadEmissiveFactor(prog.uEmissiveFactorLoc, item.emissiveR, item.emissiveG, item.emissiveB)) {
                uniformUploads++
            }
            if (state.shouldUploadModel(prog.uModelLoc, item.modelMatrix)) uniformUploads++
            if (state.shouldUploadColor(prog.uColorLoc, item.colorR, item.colorG, item.colorB, item.colorA)) {
                uniformUploads++
            }
            if (state.shouldUploadUvTransform(
                    prog.uUvTransformLoc,
                    item.repeatU,
                    item.repeatV,
                    item.offsetU,
                    item.offsetV,
                )
            ) {
                uniformUploads++
            }
            if (state.shouldUploadUvRot(prog.uUvRotLoc, item.cosRot, item.sinRot)) uniformUploads++
            if (state.shouldUploadTexFlipY(prog.uTexFlipYLoc, item.textureGlId != 0 && item.textureFlipY)) {
                uniformUploads++
            }
            if (state.shouldUploadAlphaCutoff(prog.uAlphaCutoffLoc, item.alphaCutoff)) uniformUploads++
            if (state.shouldUploadGlow(prog.uGlowLoc, item.glow)) uniformUploads++
            if (state.shouldUploadFullbright(prog.uFullbrightLoc, item.fullbright)) uniformUploads++
        }

        if (state.shouldRestoreTextureUnit0()) activeTextureCalls++

        return DrawLoopMetrics(0, uniformUploads, activeTextureCalls, sink)
    }

    @Test
    fun boneUboTrackingReuploadsWhenCountChangesForSameArrayAndPersistsAcrossProgramReset() {
        val state = GlesDrawShadowState()
        val bonesA = FloatArray(56 * 16)
        val bonesB = FloatArray(56 * 16)

        state.beginPass(initialCullEnabled = true)

        // First upload succeeds; identical (ref, count) is skipped.
        assertTrue(state.shouldUploadBoneUbo(bonesA, 16))
        assertFalse(state.shouldUploadBoneUbo(bonesA, 16))

        // Per-program reset() does not invalidate pass-level UBO binding.
        state.reset()
        assertFalse(state.shouldUploadBoneUbo(bonesA, 16))

        // Changing bone count for the SAME FloatArray reference must trigger re-upload.
        assertTrue(state.shouldUploadBoneUbo(bonesA, 32))
        assertFalse(state.shouldUploadBoneUbo(bonesA, 32))

        // Changing FloatArray reference with the same count must trigger re-upload.
        assertTrue(state.shouldUploadBoneUbo(bonesB, 32))
        assertFalse(state.shouldUploadBoneUbo(bonesB, 32))

        // Non-positive counts never upload.
        assertFalse(state.shouldUploadBoneUbo(bonesA, 0))

        // Starting a new pass invalidates UBO shadow state.
        state.beginPass(initialCullEnabled = true)
        assertTrue(state.shouldUploadBoneUbo(bonesB, 32))
    }

    @Test
    fun cullFaceTrackingRestoresPassEntryStateAfterDoubleSidedItem() {
        val state = GlesDrawShadowState()

        // Opaque pass enters with GL_CULL_FACE enabled.
        state.beginPass(initialCullEnabled = true)
        assertTrue(state.isCullFaceEnabled)

        // Single-sided item keeps culling enabled without state change.
        assertFalse(state.shouldChangeCullFace(wantCull = true))
        assertFalse(state.shouldRestoreCullFace())

        // Double-sided item disables culling; pass exit must restore GL_CULL_FACE.
        assertTrue(state.shouldChangeCullFace(wantCull = false))
        assertFalse(state.isCullFaceEnabled)
        assertFalse(state.shouldChangeCullFace(wantCull = false))
        assertTrue(state.shouldRestoreCullFace())
        assertTrue(state.isCullFaceEnabled)
        assertFalse(state.shouldRestoreCullFace())

        // Opaque pass that flips double-sided then back to single-sided needs no exit restore.
        state.beginPass(initialCullEnabled = true)
        assertTrue(state.shouldChangeCullFace(wantCull = false))
        assertTrue(state.shouldChangeCullFace(wantCull = true))
        assertFalse(state.shouldRestoreCullFace())

        // Transparent pass enters with GL_CULL_FACE disabled and stays disabled.
        state.beginPass(initialCullEnabled = false)
        assertFalse(state.isCullFaceEnabled)
        assertFalse(state.shouldChangeCullFace(wantCull = false))
        assertFalse(state.shouldRestoreCullFace())
    }
}
