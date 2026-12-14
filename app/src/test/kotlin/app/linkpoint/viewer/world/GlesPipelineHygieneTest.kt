package app.linkpoint.viewer.world

import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvSample
import app.linkpoint.core.env.RegionEnvironment
import app.linkpoint.core.env.SkyState
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesEglErrorPolicy
import app.linkpoint.viewer.world.gles.GlesEglStatus
import app.linkpoint.viewer.world.gles.GlesOffscreenFormatPolicy
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import app.linkpoint.viewer.world.gles.GlesSkyColorPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pure-Kotlin JVM unit tests for targeted GLES 3.0 pipeline fixes and state hygiene:
 * - Offscreen 24-bit depth and HDR floating-point color target selection with ES 2.0 / fallback
 * - EGL_CONTEXT_LOST classification vs surface errors
 * - Fullbright PBR / emissive shader routing and ES 3.0 fragment emissive ordering
 * - Linear vs tone-mapped sky color selection and sunDiffuse vs lightDiffuse separation
 * - Sky disc horizon gating on raw d.z > 0.0 and GL state restoration contracts
 */
class GlesPipelineHygieneTest {
    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file =
            candidates.firstOrNull { it.exists() }
                ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun baseDrawItem(
        fullbright: Boolean = false,
        isRigged: Boolean = false,
        boneMatrices: FloatArray? = null,
        isPbr: Boolean = false,
        emissiveR: Float = 0f,
        emissiveG: Float = 0f,
        emissiveB: Float = 0f,
        hasEmissiveMap: Boolean = false,
        baseKhr: TextureTransform? = null,
        emissiveKhr: TextureTransform? = null,
    ): GlesDrawItem<String> = GlesDrawItem(
        localId = 1L,
        mesh = "mesh",
        modelMatrix = FloatArray(16),
        textureGlId = 1,
        colorR = 1f,
        colorG = 1f,
        colorB = 1f,
        colorA = 1f,
        fullbright = fullbright,
        isRigged = isRigged,
        boneMatrices = boneMatrices,
        isPbr = isPbr,
        emissiveR = emissiveR,
        emissiveG = emissiveG,
        emissiveB = emissiveB,
        hasEmissiveMap = hasEmissiveMap,
        baseKhr = baseKhr,
        emissiveKhr = emissiveKhr,
    )

    @Test
    fun offscreenDepthFormatPolicyPrefers24BitOnEs3AndFallsBackTo16Bit() {
        assertEquals(
            listOf(
                GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT24,
                GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT16,
            ),
            GlesOffscreenFormatPolicy.depthRenderbufferFormats(isEs3 = true),
        )
        assertEquals(
            listOf(GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT16),
            GlesOffscreenFormatPolicy.depthRenderbufferFormats(isEs3 = false),
        )

        // ES 3.0 picks 24-bit when supported.
        assertEquals(
            GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT24,
            GlesOffscreenFormatPolicy.selectDepthRenderbufferFormat(isEs3 = true) { true },
        )

        // ES 3.0 falls back to 16-bit when 24-bit completeness fails.
        assertEquals(
            GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT16,
            GlesOffscreenFormatPolicy.selectDepthRenderbufferFormat(isEs3 = true) {
                it == GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT16
            },
        )

        // ES 2.0 never probes 24-bit.
        val probedEs2 = mutableListOf<Int>()
        assertEquals(
            GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT16,
            GlesOffscreenFormatPolicy.selectDepthRenderbufferFormat(isEs3 = false) { fmt ->
                probedEs2 += fmt
                true
            },
        )
        assertEquals(listOf(GlesOffscreenFormatPolicy.GL_DEPTH_COMPONENT16), probedEs2)

        // All rejected returns null.
        assertNull(GlesOffscreenFormatPolicy.selectDepthRenderbufferFormat(isEs3 = true) { false })
    }

    @Test
    fun offscreenColorFormatPolicyProbesHdrFloatTargetsWithRgba8Fallback() {
        assertEquals(
            listOf(
                GlesOffscreenFormatPolicy.SPEC_RGBA16F,
                GlesOffscreenFormatPolicy.SPEC_R11F_G11F_B10F,
                GlesOffscreenFormatPolicy.SPEC_RGBA8,
            ),
            GlesOffscreenFormatPolicy.colorTargetCandidates(isEs3 = true),
        )
        assertEquals(
            listOf(GlesOffscreenFormatPolicy.SPEC_RGBA_ES2),
            GlesOffscreenFormatPolicy.colorTargetCandidates(isEs3 = false),
        )

        // Prefers RGBA16F when supported.
        val rgba16f = GlesOffscreenFormatPolicy.selectColorTarget(isEs3 = true) { true }
        assertEquals(GlesOffscreenFormatPolicy.SPEC_RGBA16F, rgba16f)
        assertTrue(rgba16f!!.isHdrFloat)

        // Falls back to R11F_G11F_B10F when RGBA16F is rejected.
        val r11g11b10 =
            GlesOffscreenFormatPolicy.selectColorTarget(isEs3 = true) {
                it != GlesOffscreenFormatPolicy.SPEC_RGBA16F
            }
        assertEquals(GlesOffscreenFormatPolicy.SPEC_R11F_G11F_B10F, r11g11b10)
        assertTrue(r11g11b10!!.isHdrFloat)

        // Falls back to RGBA8 when all floating-point targets are rejected.
        val rgba8 = GlesOffscreenFormatPolicy.selectColorTarget(isEs3 = true) { !it.isHdrFloat }
        assertEquals(GlesOffscreenFormatPolicy.SPEC_RGBA8, rgba8)
        assertFalse(rgba8!!.isHdrFloat)

        // ES 2.0 only selects 8-bit GL_RGBA.
        val es2 = GlesOffscreenFormatPolicy.selectColorTarget(isEs3 = false) { true }
        assertEquals(GlesOffscreenFormatPolicy.SPEC_RGBA_ES2, es2)
        assertFalse(es2!!.isHdrFloat)
    }

    @Test
    fun eglErrorPolicyDistinguishesContextLostFromSurfaceErrors() {
        assertEquals(
            GlesEglStatus.OK,
            GlesEglErrorPolicy.classify(succeeded = true, eglError = GlesEglErrorPolicy.EGL_SUCCESS),
        )
        assertEquals(
            GlesEglStatus.OK,
            GlesEglErrorPolicy.classify(succeeded = true, eglError = GlesEglErrorPolicy.EGL_CONTEXT_LOST),
        )
        assertEquals(
            GlesEglStatus.CONTEXT_LOST,
            GlesEglErrorPolicy.classify(succeeded = false, eglError = GlesEglErrorPolicy.EGL_CONTEXT_LOST),
        )
        assertEquals(
            GlesEglStatus.SURFACE_ERROR,
            GlesEglErrorPolicy.classify(succeeded = false, eglError = 0x300D), // EGL_BAD_SURFACE
        )
        assertEquals(
            GlesEglStatus.SURFACE_ERROR,
            GlesEglErrorPolicy.classify(succeeded = false, eglError = 0x300B), // EGL_BAD_NATIVE_WINDOW
        )
    }

    @Test
    fun windowSurfaceAttachmentPropagatesCreateAndMakeCurrentStatuses() {
        // Not ready when initialization or config fails.
        var detachCalls = 0
        var createCalls = 0
        var makeCurrentCalls = 0
        var attachedCalls = 0
        assertEquals(
            GlesEglStatus.NOT_READY,
            GlesEglErrorPolicy.attachWindowSurface(
                ensureReady = { false },
                detachCurrent = { detachCalls++ },
                createWindowSurface = {
                    createCalls++
                    GlesEglStatus.OK
                },
                makeCurrentWindow = {
                    makeCurrentCalls++
                    GlesEglStatus.OK
                },
                onAttached = { attachedCalls++ },
            ),
        )
        assertEquals(0, detachCalls)
        assertEquals(0, createCalls)
        assertEquals(0, makeCurrentCalls)
        assertEquals(0, attachedCalls)

        // Healthy attach succeeds and invokes onAttached once after detaching any prior surface.
        detachCalls = 0
        attachedCalls = 0
        assertEquals(
            GlesEglStatus.OK,
            GlesEglErrorPolicy.attachWindowSurface(
                ensureReady = { true },
                detachCurrent = { detachCalls++ },
                createWindowSurface = { GlesEglStatus.OK },
                makeCurrentWindow = { GlesEglStatus.OK },
                onAttached = { attachedCalls++ },
            ),
        )
        assertEquals(1, detachCalls)
        assertEquals(1, attachedCalls)

        // Window surface creation failures propagate CONTEXT_LOST and SURFACE_ERROR without calling makeCurrentWindow.
        for ((eglError, expected) in listOf(
            GlesEglErrorPolicy.EGL_CONTEXT_LOST to GlesEglStatus.CONTEXT_LOST,
            0x300D to GlesEglStatus.SURFACE_ERROR,
        )) {
            detachCalls = 0
            makeCurrentCalls = 0
            attachedCalls = 0
            val status =
                GlesEglErrorPolicy.attachWindowSurface(
                    ensureReady = { true },
                    detachCurrent = { detachCalls++ },
                    createWindowSurface = { GlesEglErrorPolicy.classify(succeeded = false, eglError = eglError) },
                    makeCurrentWindow = {
                        makeCurrentCalls++
                        GlesEglStatus.OK
                    },
                    onAttached = { attachedCalls++ },
                )
            assertEquals(expected, status)
            assertEquals(1, detachCalls)
            assertEquals(0, makeCurrentCalls)
            assertEquals(0, attachedCalls)
        }

        // makeCurrentWindow failures detach the newly created window surface and propagate CONTEXT_LOST / SURFACE_ERROR.
        for (failureStatus in listOf(GlesEglStatus.CONTEXT_LOST, GlesEglStatus.SURFACE_ERROR)) {
            detachCalls = 0
            attachedCalls = 0
            val status =
                GlesEglErrorPolicy.attachWindowSurface(
                    ensureReady = { true },
                    detachCurrent = { detachCalls++ },
                    createWindowSurface = { GlesEglStatus.OK },
                    makeCurrentWindow = { failureStatus },
                    onAttached = { attachedCalls++ },
                )
            assertEquals(failureStatus, status)
            assertEquals(2, detachCalls)
            assertEquals(0, attachedCalls)
        }
    }

    @Test
    fun fullbrightShaderRoutingPreservesPbrAndEmissiveFacesWhileKeepingUnlitFastPath() {
        // Non-PBR, non-emissive fullbright keeps existing PRIM_UNLIT fast path.
        val plainFullbright = baseDrawItem(fullbright = true)
        assertFalse(GlesDrawListPlanner.requiresLitFullbright(plainFullbright))
        assertEquals(GlesShaderProgramId.PRIM_UNLIT, GlesDrawListPlanner.resolveProgramId(plainFullbright))

        // Fullbright PBR face routes to PRIM_LIT so KHR UV transforms and PBR parameters stay active.
        val pbrFullbright = baseDrawItem(fullbright = true, isPbr = true)
        assertTrue(GlesDrawListPlanner.requiresLitFullbright(pbrFullbright))
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(pbrFullbright))

        // Fullbright face with emissive map or emissive factor routes to PRIM_LIT.
        val emissiveMapFullbright = baseDrawItem(fullbright = true, hasEmissiveMap = true)
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(emissiveMapFullbright))

        val emissiveFactorFullbright = baseDrawItem(fullbright = true, emissiveG = 0.75f)
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(emissiveFactorFullbright))

        // Fullbright face with KHR base UV transform routes to PRIM_LIT.
        val khrFullbright = baseDrawItem(fullbright = true, baseKhr = TextureTransform(0.1f, 0.2f, 2.0f, 2.0f, 0.5f))
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(khrFullbright))

        // Rigged fullbright face always stays on RIGGED_MESH.
        val riggedFullbright = baseDrawItem(fullbright = true, isRigged = true, boneMatrices = FloatArray(16), isPbr = true)
        assertEquals(GlesShaderProgramId.RIGGED_MESH, GlesDrawListPlanner.resolveProgramId(riggedFullbright))

        // Standard lit face stays on PRIM_LIT.
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(baseDrawItem(fullbright = false)))
    }

    @Test
    fun skyColorPolicyUsesLinearRadianceOffscreenToneMapDirectAndSunDiffuseForSunColor() {
        val baseSample = RegionEnvironment(cycle = null, dayLength = 14400.0, dayOffset = 0.0).sample(0.0)
        // Construct a night-like state where lightDiffuse is cool moonlight while sunDiffuse is warm sunlight.
        val nightState =
            SkyState(
                sunDirection = doubleArrayOf(0.0, 0.0, -0.5),
                moonDirection = doubleArrayOf(0.0, 0.3, 0.95),
                sunUp = false,
                moonUp = true,
                lightDirection = doubleArrayOf(0.0, 0.3, 0.95),
                lightDiffuse = doubleArrayOf(0.15, 0.20, 0.38),
                sunMoonGlowFactor = 0.0,
                sunDiffuse = doubleArrayOf(1.0, 0.88, 0.65),
                sunAmbient = baseSample.state.sunAmbient,
                moonDiffuse = doubleArrayOf(0.15, 0.20, 0.38),
                moonAmbient = baseSample.state.moonAmbient,
            )
        val nightSample = EnvSample(baseSample.sky, baseSample.water, nightState, estimated = false)

        val offscreen = GlesSkyColorPolicy.resolve(nightSample, directToneMap = false)
        val direct = GlesSkyColorPolicy.resolve(nightSample, directToneMap = true)

        val expectedRawHorizon = Env.atmosphereColor(nightSample.sky, nightState, doubleArrayOf(1.0, 0.0, 0.05))
        val expectedMappedHorizon = Env.toneMapSky(expectedRawHorizon)
        val expectedRawZenith = Env.atmosphereColor(nightSample.sky, nightState, doubleArrayOf(0.0, 0.0, 1.0))
        val expectedMappedZenith = Env.toneMapSky(expectedRawZenith)

        assertArrayEquals(
            floatArrayOf(
                expectedRawHorizon[0].toFloat(),
                expectedRawHorizon[1].toFloat(),
                expectedRawHorizon[2].toFloat(),
            ),
            offscreen.horizon,
            1e-5f,
        )
        assertArrayEquals(
            floatArrayOf(
                expectedRawZenith[0].toFloat(),
                expectedRawZenith[1].toFloat(),
                expectedRawZenith[2].toFloat(),
            ),
            offscreen.zenith,
            1e-5f,
        )
        assertArrayEquals(
            floatArrayOf(
                expectedMappedHorizon[0].toFloat(),
                expectedMappedHorizon[1].toFloat(),
                expectedMappedHorizon[2].toFloat(),
            ),
            direct.horizon,
            1e-5f,
        )
        assertArrayEquals(
            floatArrayOf(
                expectedMappedZenith[0].toFloat(),
                expectedMappedZenith[1].toFloat(),
                expectedMappedZenith[2].toFloat(),
            ),
            direct.zenith,
            1e-5f,
        )

        // sunColor must use st.sunDiffuse (warm sun), NOT st.lightDiffuse (cool moon).
        assertArrayEquals(floatArrayOf(1.0f, 0.88f, 0.65f), offscreen.sunColor, 1e-5f)
        assertArrayEquals(floatArrayOf(0.15f, 0.20f, 0.38f), offscreen.sceneLightColor, 1e-5f)

        // Selection helper picks linear vs tone-mapped without allocating.
        val lin = floatArrayOf(1.5f, 1.2f, 0.9f)
        val mapped = floatArrayOf(0.7f, 0.6f, 0.5f)
        assertSame(lin, GlesSkyColorPolicy.selectHorizonZenith(lin, mapped, directToneMap = false))
        assertSame(mapped, GlesSkyColorPolicy.selectHorizonZenith(lin, mapped, directToneMap = true))
    }

    @Test
    fun skyAndLitShadersEnforceHorizonMaskAndPostFullbrightEmissive() {
        for (useEs3 in listOf(true, false)) {
            val label = if (useEs3) "ES3" else "ES2"
            val skyFs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.SKY, useEs3 = useEs3).fragmentSource
            assertTrue("$label SKY must derive horizonMask from raw d.z", skyFs.contains("float horizonMask = smoothstep(0.0, 0.04, d.z);"))
            assertTrue("$label SKY must gate sunDisc with horizonMask", skyFs.contains("sunDisc = smoothstep(0.9982, 0.9994, sunDot) * horizonMask;"))
            assertTrue("$label SKY must gate sunHalo with horizonMask", skyFs.contains("sunHalo =") && skyFs.contains("* horizonMask;"))
            assertTrue("$label SKY must gate moonDisc with horizonMask", skyFs.contains("moonDisc = smoothstep(0.9986, 0.9996, moonDot) * horizonMask;"))
        }

        val litEs3Fs = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_LIT, useEs3 = true).fragmentSource
        assertTrue(
            "ES3 PRIM_LIT must add emissive after the uFullbright mix",
            litEs3Fs.contains("mix(shaded, base.rgb, clamp(uFullbright, 0.0, 1.0)) + emissive"),
        )
        assertFalse(
            "ES3 PRIM_LIT must not bury emissive inside pbrLin before uFullbright mix",
            litEs3Fs.contains("envDiff + envSpec + direct + emissive"),
        )
    }

    @Test
    fun rendererContextRecoveryPerViewCameraAndStateHygieneContractsAreWired() {
        val rendererSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val envSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesEnvironmentPasses.kt")
        val postSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesPostBloomPass.kt")
        val texSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesTextureCache.kt")

        // Guardrail: camera clip planes must remain unchanged.
        assertTrue(rendererSrc.contains("const val CAMERA_NEAR = 0.1f"))
        assertTrue(rendererSrc.contains("const val CAMERA_FAR = 1000f"))

        // Context-loss recovery and per-view camera scratch buffer.
        assertTrue(rendererSrc.contains("private fun handleContextLost()"))
        assertTrue(rendererSrc.contains("GlesEglStatus.CONTEXT_LOST"))
        assertTrue(rendererSrc.contains("glContext.attachWindowSurfaceStatus(holder.surface)"))
        assertTrue(rendererSrc.contains("handleContextLost(holder.surface)"))
        assertTrue(rendererSrc.contains("uniformBuffers.resetAfterContextLoss()"))
        assertTrue(rendererSrc.contains("private val viewCamPos = FloatArray(3)"))
        assertTrue(rendererSrc.contains("camPos = viewCamPos"))
        assertTrue(rendererSrc.contains("GlesDrawListPlanner.resolveProgramId(item)"))

        // GL state restoration in weather, god rays, and texture uploads.
        assertTrue(envSrc.contains("GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)"))
        assertTrue(envSrc.contains("GLES20.glEnable(GLES20.GL_CULL_FACE)"))
        assertTrue(postSrc.contains("GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)"))
        assertTrue(postSrc.contains("GLES20.glEnable(GLES20.GL_CULL_FACE)"))
        assertTrue(texSrc.contains("GLES20.glActiveTexture(GLES20.GL_TEXTURE0)"))
        assertTrue(texSrc.contains("GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)"))
    }
}
