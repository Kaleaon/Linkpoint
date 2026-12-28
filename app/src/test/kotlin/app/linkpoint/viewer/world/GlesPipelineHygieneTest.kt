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
import app.linkpoint.viewer.world.gles.MAX_GL_ERROR_DRAIN_ITERATIONS
import app.linkpoint.viewer.world.gles.allocateShadowDepthTextureWithFallback
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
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
    fun offscreenColorFormatPolicySelectsRgba8WhenHdrIsNotRequired() {
        assertEquals(
            listOf(GlesOffscreenFormatPolicy.SPEC_RGBA8),
            GlesOffscreenFormatPolicy.colorTargetCandidates(isEs3 = true, requireHdr = false),
        )
        assertEquals(
            listOf(GlesOffscreenFormatPolicy.SPEC_RGBA_ES2),
            GlesOffscreenFormatPolicy.colorTargetCandidates(isEs3 = false, requireHdr = false),
        )

        val probedEs3Sdr = mutableListOf<String>()
        val sdrTarget =
            GlesOffscreenFormatPolicy.selectColorTarget(isEs3 = true, requireHdr = false) { spec ->
                probedEs3Sdr += spec.label
                true
            }
        assertEquals(GlesOffscreenFormatPolicy.SPEC_RGBA8, sdrTarget)
        assertFalse(sdrTarget!!.isHdrFloat)
        assertEquals(listOf(GlesOffscreenFormatPolicy.SPEC_RGBA8.label), probedEs3Sdr)

        val hdrTarget = GlesOffscreenFormatPolicy.selectColorTarget(isEs3 = true, requireHdr = true) { true }
        assertEquals(GlesOffscreenFormatPolicy.SPEC_RGBA16F, hdrTarget)
        assertTrue(hdrTarget!!.isHdrFloat)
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
    fun windowSurfaceErrorRecoveryDetachesReattachesEscalatesAndAvoidsRetryLoops() {
        // 1. Destroyed renderer skips pacing reset, detach, and re-attach.
        val destroyedEvents = mutableListOf<String>()
        assertEquals(
            GlesEglStatus.NOT_READY,
            GlesEglErrorPolicy.recoverWindowSurface(
                destroyed = true,
                hasValidSurface = true,
                resetPacing = { destroyedEvents += "resetPacing" },
                detachWindowSurface = { destroyedEvents += "detach" },
                attachWindowSurface = {
                    destroyedEvents += "attach"
                    GlesEglStatus.OK
                },
                onRecovered = { destroyedEvents += "recovered" },
                onContextLost = { destroyedEvents += "contextLost" },
                onAttachFailed = { destroyedEvents += "failed:$it" },
            ),
        )
        assertTrue("destroyed renderer must perform no recovery actions", destroyedEvents.isEmpty())

        // 2. Valid surface + OK re-attach resets pacing, detaches, re-attaches, and invokes onRecovered.
        val okEvents = mutableListOf<String>()
        assertEquals(
            GlesEglStatus.OK,
            GlesEglErrorPolicy.recoverWindowSurface(
                destroyed = false,
                hasValidSurface = true,
                resetPacing = { okEvents += "resetPacing" },
                detachWindowSurface = { okEvents += "detach" },
                attachWindowSurface = {
                    okEvents += "attach"
                    GlesEglStatus.OK
                },
                onRecovered = { okEvents += "recovered" },
                onContextLost = { okEvents += "contextLost" },
                onAttachFailed = { okEvents += "failed:$it" },
            ),
        )
        assertEquals(listOf("resetPacing", "detach", "attach", "recovered"), okEvents)

        // 3. Valid surface + CONTEXT_LOST escalates to onContextLost without invoking onRecovered.
        val lostEvents = mutableListOf<String>()
        assertEquals(
            GlesEglStatus.CONTEXT_LOST,
            GlesEglErrorPolicy.recoverWindowSurface(
                destroyed = false,
                hasValidSurface = true,
                resetPacing = { lostEvents += "resetPacing" },
                detachWindowSurface = { lostEvents += "detach" },
                attachWindowSurface = {
                    lostEvents += "attach"
                    GlesEglStatus.CONTEXT_LOST
                },
                onRecovered = { lostEvents += "recovered" },
                onContextLost = { lostEvents += "contextLost" },
                onAttachFailed = { lostEvents += "failed:$it" },
            ),
        )
        assertEquals(listOf("resetPacing", "detach", "attach", "contextLost"), lostEvents)

        // 4. Valid surface + SURFACE_ERROR or NOT_READY invokes onAttachFailed and stops after one attempt.
        for (failureStatus in listOf(GlesEglStatus.SURFACE_ERROR, GlesEglStatus.NOT_READY)) {
            val failEvents = mutableListOf<String>()
            assertEquals(
                failureStatus,
                GlesEglErrorPolicy.recoverWindowSurface(
                    destroyed = false,
                    hasValidSurface = true,
                    resetPacing = { failEvents += "resetPacing" },
                    detachWindowSurface = { failEvents += "detach" },
                    attachWindowSurface = {
                        failEvents += "attach"
                        failureStatus
                    },
                    onRecovered = { failEvents += "recovered" },
                    onContextLost = { failEvents += "contextLost" },
                    onAttachFailed = { failEvents += "failed:$it" },
                ),
            )
            assertEquals(listOf("resetPacing", "detach", "attach", "failed:$failureStatus"), failEvents)
        }

        // 5. Invalid surface resets pacing and detaches without attempting re-attach.
        val invalidEvents = mutableListOf<String>()
        assertEquals(
            GlesEglStatus.NOT_READY,
            GlesEglErrorPolicy.recoverWindowSurface(
                destroyed = false,
                hasValidSurface = false,
                resetPacing = { invalidEvents += "resetPacing" },
                detachWindowSurface = { invalidEvents += "detach" },
                attachWindowSurface = {
                    invalidEvents += "attach"
                    GlesEglStatus.OK
                },
                onRecovered = { invalidEvents += "recovered" },
                onContextLost = { invalidEvents += "contextLost" },
                onAttachFailed = { invalidEvents += "failed:$it" },
            ),
        )
        assertEquals(listOf("resetPacing", "detach"), invalidEvents)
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
    fun shadowProgramRoutingSeparatesMaskedCastersAndFallsBackCleanlyDuringWarmup() {
        val solidStatic = baseDrawItem()
        val maskedStatic = baseDrawItem().copy(alphaCutoff = 0.5f)
        val solidRigged = baseDrawItem(isRigged = true, boneMatrices = FloatArray(16)).copy(boneCount = 1)
        val maskedRigged = baseDrawItem(isRigged = true, boneMatrices = FloatArray(16)).copy(boneCount = 1, alphaCutoff = 0.5f)

        assertEquals(GlesShaderProgramId.SHADOW_DEPTH, GlesDrawListPlanner.resolveShadowProgramId(solidStatic))
        assertEquals(GlesShaderProgramId.SHADOW_DEPTH_MASKED, GlesDrawListPlanner.resolveShadowProgramId(maskedStatic))
        assertEquals(GlesShaderProgramId.SHADOW_RIGGED, GlesDrawListPlanner.resolveShadowProgramId(solidRigged))
        assertEquals(GlesShaderProgramId.SHADOW_RIGGED_MASKED, GlesDrawListPlanner.resolveShadowProgramId(maskedRigged))

        // Early warmup fallback: missing masked shaders fall back cleanly to unmasked shadow shaders.
        assertEquals(
            GlesShaderProgramId.SHADOW_DEPTH,
            GlesDrawListPlanner.resolveShadowProgramId(maskedStatic, maskedStaticAvailable = false),
        )
        assertEquals(
            GlesShaderProgramId.SHADOW_RIGGED,
            GlesDrawListPlanner.resolveShadowProgramId(maskedRigged, maskedRiggedAvailable = false),
        )
        assertEquals(
            GlesShaderProgramId.SHADOW_DEPTH,
            GlesDrawListPlanner.resolveShadowProgramId(
                maskedRigged,
                riggedAvailable = false,
                maskedStaticAvailable = false,
                maskedRiggedAvailable = false,
            ),
        )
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

    @Test
    fun godRaysUsesAdditiveOneBlendWithPremultipliedShaderAndRestoresState() {
        val postLines =
            readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesPostBloomPass.kt")
                .lines()
        val drawGodRaysLines =
            postLines
                .dropWhile { "fun drawGodRays(" !in it }
                .takeWhile { "fun finishAndComposite(" !in it }
        assertTrue("Expected drawGodRays method in GlesPostBloomPass.kt", drawGodRaysLines.isNotEmpty())

        val setBlendLine =
            drawGodRaysLines.indexOfFirst { "GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)" in it }
        val drawQuadLine =
            drawGodRaysLines.indexOfFirst { "drawQuad(program)" in it }
        val restoreBlendLine =
            drawGodRaysLines.indexOfFirst {
                "GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)" in it
            }

        assertTrue(
            "drawGodRays must use GL_ONE, GL_ONE additive blending for premultiplied shader output",
            setBlendLine >= 0,
        )
        assertTrue(
            "drawGodRays must not multiply premultiplied RGB by GL_SRC_ALPHA a second time",
            drawGodRaysLines.none { "GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)" in it },
        )
        assertTrue(
            "drawGodRays must configure GL_ONE, GL_ONE before drawQuad(program)",
            drawQuadLine > setBlendLine,
        )
        assertTrue(
            "drawGodRays must restore GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA after drawQuad(program)",
            restoreBlendLine > drawQuadLine,
        )

        for (useEs3 in listOf(true, false)) {
            val label = if (useEs3) "ES3" else "ES2"
            val expectedAssign = if (useEs3) "fragColor" else "gl_FragColor"
            val godRaysFs =
                GlesShaderCatalog.shaderPair(GlesShaderProgramId.GOD_RAYS, useEs3 = useEs3).fragmentSource
            assertTrue(
                "$label GOD_RAYS must output premultiplied vec4(rayCol * intensity, intensity)",
                "$expectedAssign = vec4(rayCol * intensity, intensity);" in godRaysFs,
            )
        }
    }

    @Test
    fun thermalAndOsBatterySaverUpdatesAtConstantRefreshTriggerVsyncDownscaling() {
        val coordinator = SharedFramePacingCoordinator()
        val normalTelemetry = DisplayPowerTelemetry(
            refreshRateHz = 60f,
            powerState = DevicePowerState(
                isCharging = true,
                batteryPercent = 100,
                osPowerSaveMode = false,
                thermalThrottling = false,
            ),
        )

        // Initial sync establishes appliedDisplayTelemetry at 60 Hz.
        val first = coordinator.syncDisplayTelemetry(
            telemetry = normalTelemetry,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertTrue(first.telemetryChanged)
        assertTrue(first.vsyncDirty)
        assertEquals(60f, first.decision.targetFps, 0.01f)
        assertEquals(1, first.decision.vsyncInterval)
        assertEquals(normalTelemetry, coordinator.appliedDisplayTelemetry)

        // Unchanged telemetry with forceSync = false is a no-op fast path.
        val steady = coordinator.syncDisplayTelemetry(
            telemetry = normalTelemetry,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertFalse(steady.telemetryChanged)
        assertFalse(steady.vsyncDirty)
        assertFalse(steady.budgetTierChanged)

        // Thermal throttling at the exact same 60 Hz refresh rate with forceSync = false must downscale.
        val thermalTelemetry = normalTelemetry.copy(
            powerState = normalTelemetry.powerState.copy(thermalThrottling = true),
        )
        val thermalSync = coordinator.syncDisplayTelemetry(
            telemetry = thermalTelemetry,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertTrue(thermalSync.telemetryChanged)
        assertTrue(thermalSync.vsyncDirty)
        assertEquals(30f, thermalSync.decision.targetFps, 0.01f)
        assertEquals(2, thermalSync.decision.vsyncInterval)
        assertEquals(thermalTelemetry, coordinator.appliedDisplayTelemetry)

        // Returning to normal thermal state at constant 60 Hz restores full refresh rate.
        val recoveredSync = coordinator.syncDisplayTelemetry(
            telemetry = normalTelemetry,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertTrue(recoveredSync.telemetryChanged)
        assertTrue(recoveredSync.vsyncDirty)
        assertEquals(60f, recoveredSync.decision.targetFps, 0.01f)
        assertEquals(1, recoveredSync.decision.vsyncInterval)
        assertEquals(normalTelemetry, coordinator.appliedDisplayTelemetry)

        // OS Battery Saver at constant 60 Hz with forceSync = false must also downscale immediately.
        val batterySaverTelemetry = normalTelemetry.copy(
            powerState = normalTelemetry.powerState.copy(osPowerSaveMode = true),
        )
        val batterySaverSync = coordinator.syncDisplayTelemetry(
            telemetry = batterySaverTelemetry,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = false,
        )
        assertTrue(batterySaverSync.telemetryChanged)
        assertTrue(batterySaverSync.vsyncDirty)
        assertEquals(30f, batterySaverSync.decision.targetFps, 0.01f)
        assertEquals(2, batterySaverSync.decision.vsyncInterval)
        assertEquals(batterySaverTelemetry, coordinator.appliedDisplayTelemetry)

        // Explicit forceSync = true (e.g. reattaching an already-valid Surface) still re-applies frame rate.
        val dirtyReapply = coordinator.syncDisplayTelemetry(
            telemetry = batterySaverTelemetry,
            vsyncMode = VSyncMode.ADAPTIVE,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertFalse(dirtyReapply.telemetryChanged)
        assertTrue(dirtyReapply.vsyncDirty)
        assertEquals(30f, dirtyReapply.decision.targetFps, 0.01f)
        assertEquals(2, dirtyReapply.decision.vsyncInterval)
    }

    @Test
    fun surfaceReattachRemovesPriorCallbackDeduplicatesAndRejectsStaleCallbacks() {
        class FakeHolder(val name: String) {
            var callbackCount: Int = 0
        }
        class FakeSurfaceView(val holder: FakeHolder)

        val holderA = FakeHolder("A")
        val holderB = FakeHolder("B")
        val viewA = FakeSurfaceView(holderA)
        val viewB = FakeSurfaceView(holderB)

        var attached: FakeSurfaceView? = null
        var replaceCount = 0
        var activeEglSurfaceAttached = false
        val events = mutableListOf<String>()

        fun attachView(sv: FakeSurfaceView) {
            SurfaceCallbackPolicy.attach(
                previousSurface = attached,
                newSurface = sv,
                holderOf = { it.holder },
                removeCallback = { h ->
                    if (h.callbackCount > 0) h.callbackCount--
                    events += "remove:${h.name}"
                },
                addCallback = { h ->
                    h.callbackCount++
                    events += "add:${h.name}:attached=${attached?.holder?.name}"
                },
                onReplaceSurface = {
                    replaceCount++
                    activeEglSurfaceAttached = false
                    events += "replace"
                },
                onAttachSurface = { next ->
                    attached = next
                    events += "attach:${next.holder.name}"
                },
            )
        }

        // First attach registers callback once on viewA without running replacement cleanup.
        attachView(viewA)
        assertSame(viewA, attached)
        assertEquals(0, replaceCount)
        assertEquals(1, holderA.callbackCount)

        // Repeated attach with the same view does not trigger replacement or duplicate callbacks.
        attachView(viewA)
        assertEquals(0, replaceCount)
        assertEquals(1, holderA.callbackCount)

        // Active holder's surfaceCreated attaches EGL surface.
        assertTrue(SurfaceCallbackPolicy.shouldHandleCallback(destroyed = false, callbackHolder = holderA, attachedHolder = attached?.holder))
        activeEglSurfaceAttached = true

        // Reattaching to viewB removes callback from holderA, detaches prior surface, sets attached=viewB, then adds callback on holderB.
        events.clear()
        attachView(viewB)
        assertSame(viewB, attached)
        assertEquals(1, replaceCount)
        assertEquals(0, holderA.callbackCount)
        assertEquals(1, holderB.callbackCount)
        assertFalse(activeEglSurfaceAttached)
        assertEquals(
            listOf("remove:A", "replace", "attach:B", "remove:B", "add:B:attached=B"),
            events,
        )

        // New holderB creates its EGL surface.
        assertTrue(SurfaceCallbackPolicy.shouldHandleCallback(destroyed = false, callbackHolder = holderB, attachedHolder = attached?.holder))
        activeEglSurfaceAttached = true

        // Late surfaceCreated / surfaceChanged / surfaceDestroyed from stale holderA must be ignored, leaving holderB's surface attached.
        assertFalse(SurfaceCallbackPolicy.shouldHandleCallback(destroyed = false, callbackHolder = holderA, attachedHolder = attached?.holder))
        if (SurfaceCallbackPolicy.shouldHandleCallback(destroyed = false, callbackHolder = holderA, attachedHolder = attached?.holder)) {
            activeEglSurfaceAttached = false
        }
        assertTrue(activeEglSurfaceAttached)

        // After destroy(), even callbacks for the active holderB are rejected.
        assertFalse(SurfaceCallbackPolicy.shouldHandleCallback(destroyed = true, callbackHolder = holderB, attachedHolder = attached?.holder))
    }

    @Test
    fun shadowDepthProbeDrainsStaleGlErrorsBefore24BitAllocation() {
        val glNoError = 0
        val glInvalidEnum = 0x0500
        val glInvalidOperation = 0x0502
        val errorQueue = ArrayDeque(listOf(glInvalidEnum, glInvalidOperation))
        val events = mutableListOf<String>()

        val ok = allocateShadowDepthTextureWithFallback(
            glNoError = glNoError,
            getError = {
                val err = if (errorQueue.isEmpty()) glNoError else errorQueue.removeFirst()
                events += "getError:$err"
                err
            },
            allocate24Bit = {
                events += "alloc24"
            },
            allocate16Bit = {
                events += "alloc16"
            },
        )

        assertTrue(ok)
        assertEquals(
            listOf(
                "getError:$glInvalidEnum",
                "getError:$glInvalidOperation",
                "getError:$glNoError",
                "alloc24",
                "getError:$glNoError",
            ),
            events,
        )
    }

    @Test
    fun shadowDepthProbeFallsBackTo16BitWhen24BitAllocationFails() {
        val glNoError = 0
        val glInvalidEnum = 0x0500
        val errorQueue = ArrayDeque<Int>()
        val events = mutableListOf<String>()

        val ok = allocateShadowDepthTextureWithFallback(
            glNoError = glNoError,
            getError = {
                val err = if (errorQueue.isEmpty()) glNoError else errorQueue.removeFirst()
                events += "getError:$err"
                err
            },
            allocate24Bit = {
                events += "alloc24"
                errorQueue.addLast(glInvalidEnum)
            },
            allocate16Bit = {
                events += "alloc16"
            },
        )

        assertTrue(ok)
        assertEquals(
            listOf(
                "getError:$glNoError",
                "alloc24",
                "getError:$glInvalidEnum",
                "alloc16",
                "getError:$glNoError",
            ),
            events,
        )
    }

    @Test
    fun shadowDepthProbeReturnsFalseWhenBoth24BitAnd16BitFail() {
        val glNoError = 0
        val glOutOfMemory = 0x0505
        val errorQueue = ArrayDeque<Int>()
        var alloc24Calls = 0
        var alloc16Calls = 0

        val ok = allocateShadowDepthTextureWithFallback(
            glNoError = glNoError,
            getError = {
                if (errorQueue.isEmpty()) glNoError else errorQueue.removeFirst()
            },
            allocate24Bit = {
                alloc24Calls++
                errorQueue.addLast(glOutOfMemory)
            },
            allocate16Bit = {
                alloc16Calls++
                errorQueue.addLast(glOutOfMemory)
            },
        )

        assertFalse(ok)
        assertEquals(1, alloc24Calls)
        assertEquals(1, alloc16Calls)
    }

    @Test
    fun shadowDepthProbeBoundsDrainLoopWhenGlGetErrorStaysNonZero() {
        val glNoError = 0
        val glContextLost = 0x0507
        var getErrorCalls = 0
        var alloc24Calls = 0
        var alloc16Calls = 0

        val ok = allocateShadowDepthTextureWithFallback(
            glNoError = glNoError,
            getError = {
                getErrorCalls++
                glContextLost
            },
            allocate24Bit = { alloc24Calls++ },
            allocate16Bit = { alloc16Calls++ },
        )

        assertFalse(ok)
        assertEquals(MAX_GL_ERROR_DRAIN_ITERATIONS + 2, getErrorCalls)
        assertEquals(1, alloc24Calls)
        assertEquals(1, alloc16Calls)
    }
}
