package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import android.opengl.GLES30
import app.linkpoint.core.env.AuroraAtmosphereFrame
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.ResolvedCinematicGrade
import app.linkpoint.core.scene.ToneMapperCurve
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Color-attachment format descriptor probed by [GlesOffscreenFormatPolicy] when allocating
 * offscreen scene, bloom, and DoF framebuffers.
 */
internal data class GlesColorTargetSpec(
    val internalFormat: Int,
    val format: Int,
    val type: Int,
    val isHdrFloat: Boolean,
    val label: String,
)

/**
 * Pure-Kotlin format selection policy for [GlesPostBloomPass] offscreen depth renderbuffers
 * and color textures so JVM unit tests can verify ES 3.0 HDR/24-bit preference and ES 2.0 /
 * driver-rejection fallbacks without an active EGL context.
 */
internal object GlesOffscreenFormatPolicy {
    const val GL_DEPTH_COMPONENT24: Int = 0x81A6
    const val GL_DEPTH_COMPONENT16: Int = 0x81A5
    const val GL_RGBA16F: Int = 0x881A
    const val GL_R11F_G11F_B10F: Int = 0x8C3A
    const val GL_RGBA8: Int = 0x8058
    const val GL_RGBA: Int = 0x1908
    const val GL_RGB: Int = 0x1907
    const val GL_HALF_FLOAT: Int = 0x140B
    const val GL_UNSIGNED_INT_10F_11F_11F_REV: Int = 0x8C3B
    const val GL_UNSIGNED_BYTE: Int = 0x1401

    val SPEC_RGBA16F: GlesColorTargetSpec =
        GlesColorTargetSpec(
            internalFormat = GL_RGBA16F,
            format = GL_RGBA,
            type = GL_HALF_FLOAT,
            isHdrFloat = true,
            label = "RGBA16F",
        )

    val SPEC_R11F_G11F_B10F: GlesColorTargetSpec =
        GlesColorTargetSpec(
            internalFormat = GL_R11F_G11F_B10F,
            format = GL_RGB,
            type = GL_UNSIGNED_INT_10F_11F_11F_REV,
            isHdrFloat = true,
            label = "R11F_G11F_B10F",
        )

    val SPEC_RGBA8: GlesColorTargetSpec =
        GlesColorTargetSpec(
            internalFormat = GL_RGBA8,
            format = GL_RGBA,
            type = GL_UNSIGNED_BYTE,
            isHdrFloat = false,
            label = "RGBA8",
        )

    val SPEC_RGBA_ES2: GlesColorTargetSpec =
        GlesColorTargetSpec(
            internalFormat = GL_RGBA,
            format = GL_RGBA,
            type = GL_UNSIGNED_BYTE,
            isHdrFloat = false,
            label = "RGBA",
        )

    fun depthRenderbufferFormats(isEs3: Boolean): List<Int> = if (isEs3) {
        listOf(GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT16)
    } else {
        listOf(GL_DEPTH_COMPONENT16)
    }

    fun colorTargetCandidates(
        isEs3: Boolean,
        requireHdr: Boolean = true,
    ): List<GlesColorTargetSpec> = when {
        !isEs3 -> listOf(SPEC_RGBA_ES2)
        requireHdr -> listOf(SPEC_RGBA16F, SPEC_R11F_G11F_B10F, SPEC_RGBA8)
        else -> listOf(SPEC_RGBA8)
    }

    fun selectDepthRenderbufferFormat(
        isEs3: Boolean,
        isSupported: (Int) -> Boolean,
    ): Int? = depthRenderbufferFormats(isEs3).firstOrNull(isSupported)

    fun selectColorTarget(
        isEs3: Boolean,
        requireHdr: Boolean = true,
        isSupported: (GlesColorTargetSpec) -> Boolean,
    ): GlesColorTargetSpec? = colorTargetCandidates(isEs3, requireHdr).firstOrNull(isSupported)
}

/**
 * Pure-Kotlin attachment invalidation policy for OpenGL ES 3.0 `glInvalidateFramebuffer` calls in
 * [GlesPostBloomPass]. Reuses preallocated [IntArray] buffers to avoid per-frame heap allocations
 * on the GL thread, and returns empty arrays on OpenGL ES 2.0 where `glInvalidateFramebuffer` is
 * unavailable.
 */
internal object GlesFramebufferInvalidationPolicy {
    const val GL_COLOR_ATTACHMENT0: Int = 0x8CE0
    const val GL_DEPTH_ATTACHMENT: Int = 0x8D00

    private val EMPTY: IntArray = IntArray(0)
    private val DEPTH_ONLY: IntArray = intArrayOf(GL_DEPTH_ATTACHMENT)
    private val COLOR0_ONLY: IntArray = intArrayOf(GL_COLOR_ATTACHMENT0)
    private val COLOR0_AND_DEPTH: IntArray = intArrayOf(GL_COLOR_ATTACHMENT0, GL_DEPTH_ATTACHMENT)

    /** Attachments on `sceneFbo` that may be discarded before `glBlitFramebuffer`. */
    fun scenePreBlitAttachments(isEs3: Boolean): IntArray = if (isEs3) DEPTH_ONLY else EMPTY

    /** Attachments on `sceneFbo` (`GL_READ_FRAMEBUFFER`) that may be discarded after `glBlitFramebuffer`. */
    fun scenePostBlitAttachments(isEs3: Boolean): IntArray = if (isEs3) COLOR0_ONLY else EMPTY

    /**
     * Attachments on `sceneFbo` that may be discarded before switching to post-processing or
     * composite passes. Preserves `GL_DEPTH_ATTACHMENT` when [dofActive] is true so DoF passes
     * and the final composite can sample `sceneDepthTex`.
     */
    fun scenePreCompositeAttachments(
        isEs3: Boolean,
        dofActive: Boolean,
    ): IntArray = if (isEs3 && !dofActive) DEPTH_ONLY else EMPTY

    /**
     * Attachments on `sceneFbo` (`GL_READ_FRAMEBUFFER`) that may be discarded after the final
     * `POST_BLOOM` composite pass finishes sampling `sceneColorTex` (and `sceneDepthTex` when
     * [dofActive] is true).
     */
    fun scenePostCompositeAttachments(
        isEs3: Boolean,
        dofActive: Boolean,
    ): IntArray = when {
        !isEs3 -> EMPTY
        dofActive -> COLOR0_AND_DEPTH
        else -> COLOR0_ONLY
    }

    /**
     * Attachments on a transient offscreen color-only FBO (`bloomFboA`, `bloomFboB`, `dofFboA`,
     * `dofFboB`) that may be discarded once later passes finish reading it.
     */
    fun transientColorAttachments(isEs3: Boolean): IntArray = if (isEs3) COLOR0_ONLY else EMPTY
}

/**
 * Pure-Kotlin resolved uniform snapshot for [GlesPostBloomPass] and `POST_BLOOM` shader composite.
 * Exposed as `internal` so JVM unit tests can verify every [ResolvedCinematicGrade] field and
 * ES 2.0 / `fboBroken` / Battery Saver fallbacks without an active EGL context.
 */
internal data class GlesPostProcessUniforms(
    val offscreenEnabled: Boolean,
    val bloomActive: Boolean,
    val bloomThreshold: Float,
    val bloomStrength: Float,
    val baseExposure: Float,
    val toneMapperId: Int,
    val gradeExposureEv: Float,
    val contrast: Float,
    val saturation: Float,
    val temperature: Float,
    val tint: Float,
    val shadowsBalance: FloatArray,
    val midtonesBalance: FloatArray,
    val highlightsBalance: FloatArray,
    val threeWayRanges: FloatArray,
    val dofActive: Boolean,
    val dofFocusDistanceMeters: Float,
    val dofCocScale: Float,
    val cameraNear: Float,
    val cameraFar: Float,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GlesPostProcessUniforms) return false
        return offscreenEnabled == other.offscreenEnabled &&
            bloomActive == other.bloomActive &&
            bloomThreshold == other.bloomThreshold &&
            bloomStrength == other.bloomStrength &&
            baseExposure == other.baseExposure &&
            toneMapperId == other.toneMapperId &&
            gradeExposureEv == other.gradeExposureEv &&
            contrast == other.contrast &&
            saturation == other.saturation &&
            temperature == other.temperature &&
            tint == other.tint &&
            shadowsBalance.contentEquals(other.shadowsBalance) &&
            midtonesBalance.contentEquals(other.midtonesBalance) &&
            highlightsBalance.contentEquals(other.highlightsBalance) &&
            threeWayRanges.contentEquals(other.threeWayRanges) &&
            dofActive == other.dofActive &&
            dofFocusDistanceMeters == other.dofFocusDistanceMeters &&
            dofCocScale == other.dofCocScale &&
            cameraNear == other.cameraNear &&
            cameraFar == other.cameraFar
    }

    override fun hashCode(): Int {
        var result = offscreenEnabled.hashCode()
        result = 31 * result + bloomActive.hashCode()
        result = 31 * result + bloomThreshold.hashCode()
        result = 31 * result + bloomStrength.hashCode()
        result = 31 * result + baseExposure.hashCode()
        result = 31 * result + toneMapperId
        result = 31 * result + gradeExposureEv.hashCode()
        result = 31 * result + contrast.hashCode()
        result = 31 * result + saturation.hashCode()
        result = 31 * result + temperature.hashCode()
        result = 31 * result + tint.hashCode()
        result = 31 * result + shadowsBalance.contentHashCode()
        result = 31 * result + midtonesBalance.contentHashCode()
        result = 31 * result + highlightsBalance.contentHashCode()
        result = 31 * result + threeWayRanges.contentHashCode()
        result = 31 * result + dofActive.hashCode()
        result = 31 * result + dofFocusDistanceMeters.hashCode()
        result = 31 * result + dofCocScale.hashCode()
        result = 31 * result + cameraNear.hashCode()
        result = 31 * result + cameraFar.hashCode()
        return result
    }
}

/**
 * Pure-Kotlin FBO allocation plan for [GlesPostBloomPass] so JVM unit tests can verify that
 * Battery Saver, Picture-in-Picture, and scaled-scene-only modes allocate only `sceneFbo` without
 * creating unused bloom or DoF FBOs, and that ES 2.0 / broken-FBO fallbacks allocate nothing.
 */
internal data class GlesOffscreenAllocationPlan(
    val allocateSceneFbo: Boolean,
    val allocateBloomFbos: Boolean,
    val allocateDofFbos: Boolean,
    val allocateDepthTexture: Boolean,
    val sceneWidth: Int,
    val sceneHeight: Int,
    val preferHdrColorTarget: Boolean = true,
)

/**
 * Pure-Kotlin scene color-space routing policy for OpenGL ES 3.0:
 * - When `usePostComposite` is true, all scene passes write linear HDR radiance (`uLinearOutput = 1`,
 *   `uToneMapEnabled = 0`) into `sceneFbo` so `POST_BLOOM` performs tone mapping and `linearToSrgb`
 *   encoding exactly once when compositing to framebuffer `0`.
 * - When `usePostComposite` is false (direct-to-screen, scaled-blit, stereo, cubemap, or ES 2.0),
 *   every scene pass outputs display sRGB (`uLinearOutput = 0`, `uToneMapEnabled = 1`).
 */
internal data class GlesSceneColorSpaceMode(
    val linearOutput: Boolean,
    val directToneMap: Boolean,
    val linearOutputUniform: Float,
    val toneMapEnabledUniform: Float,
)

/**
 * Full-screen post-processing, scaled-scene FBO upscaling, cinematic color grading,
 * depth-of-field bokeh, and crepuscular god-rays pass for Linkpoint's OpenGL ES renderer.
 *
 * - On **GLES 3.0** (when post-processing or dynamic resolution scaling is active), renders the
 *   3D world into an offscreen color+depth `sceneFbo` at scaled or native scene dimensions.
 *   Allocates half-resolution `bloomFboA/B` and `dofFboA/B` only when bloom or DoF is active so
 *   Battery Saver and Picture-in-Picture allocate only `sceneFbo`.
 * - When post-processing is active, runs optional bloom/DoF and composites onto default
 *   framebuffer `0` at full native viewport dimensions. When post-processing is inactive and the
 *   scene is scaled, blits `sceneFbo` linearly to framebuffer `0` via `GLES30.glBlitFramebuffer`.
 * - On **GLES 2.0** or if any GPU rejects the FBO attachment, gracefully skips offscreen FBO
 *   allocation and lets the forward shaders render directly into framebuffer `0` with direct
 *   ACES tone mapping + analytic glow.
 * - If a mobile ES 3.0 GPU rejects sampleable depth-texture FBO attachment, falls back cleanly to a
 *   standard depth renderbuffer and disables DoF while keeping bloom, scaling, and grading active.
 * - Also drives the additive **Sun & Moon God Rays** screen-space scattering overlay on both ES 3.0 & ES 2.0.
 */
internal class GlesPostBloomPass(
    private val isEs3: Boolean,
    private val glBindFramebuffer: (target: Int, framebuffer: Int) -> Unit = GLES20::glBindFramebuffer,
    private val glViewport: (x: Int, y: Int, width: Int, height: Int) -> Unit = GLES20::glViewport,
) {
    private var quadVbo = 0
    private var sceneFbo = 0
    private var sceneColorTex = 0
    private var sceneDepthRb = 0
    private var sceneDepthTex = 0
    private var bloomFboA = 0
    private var bloomTexA = 0
    private var bloomFboB = 0
    private var bloomTexB = 0
    private var dofFboA = 0
    private var dofTexA = 0
    private var dofFboB = 0
    private var dofTexB = 0
    private var fboWidth = 0
    private var fboHeight = 0
    private var fboBroken = false
    private var bloomFbosAllocated = false
    private var depthTexAllocated = false
    private var depthTexUnsupported = false
    private var activeOffscreen = false
    private var allocatedHdrRequested = false
    private var activeColorTarget: GlesColorTargetSpec =
        if (isEs3) GlesOffscreenFormatPolicy.SPEC_RGBA8 else GlesOffscreenFormatPolicy.SPEC_RGBA_ES2

    val isOffscreenActive: Boolean get() = activeOffscreen
    val isFboBroken: Boolean get() = fboBroken
    val isBloomFbosAllocated: Boolean get() = bloomFbosAllocated
    val hasAllocatedTargets: Boolean get() = sceneFbo != 0 || bloomFbosAllocated || dofFboA != 0 || dofFboB != 0
    val isHdrColorTargetActive: Boolean get() = activeColorTarget.isHdrFloat
    val isDepthTexReady: Boolean get() = depthTexAllocated && sceneDepthTex != 0 && dofFboA != 0 && dofFboB != 0

    fun initGpuResources() {
        if (quadVbo != 0) return
        // Fullscreen quad: pos2f (clip -1..1) + uv2f (0..1)
        val verts =
            floatArrayOf(
                -1f,
                -1f,
                0f,
                0f,
                1f,
                -1f,
                1f,
                0f,
                -1f,
                1f,
                0f,
                1f,
                1f,
                1f,
                1f,
                1f,
            )
        val buf = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder())
        buf.asFloatBuffer().put(verts)
        buf.position(0)
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        quadVbo = ids[0]
        if (quadVbo != 0) {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES20.GL_STATIC_DRAW)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        }
    }

    /**
     * Prepare the render target for the 3D world pass at [sceneWidth] x [sceneHeight] (which may
     * be scaled independently of the native display viewport).
     *
     * Returns `true` when rendering into the offscreen ES 3.0 `sceneFbo`, or `false` when
     * rendering directly into the default surface framebuffer (`0`).
     */
    fun beginScenePass(
        sceneWidth: Int,
        sceneHeight: Int,
        wantOffscreenScene: Boolean,
        wantBloom: Boolean = false,
        wantDofDepth: Boolean = false,
        wantHdrColorTarget: Boolean = true,
    ): Boolean {
        activeOffscreen = false
        val plan =
            resolveAllocationPlan(
                isEs3 = isEs3,
                fboBroken = fboBroken,
                sceneWidth = sceneWidth,
                sceneHeight = sceneHeight,
                wantOffscreenScene = wantOffscreenScene,
                wantBloom = wantBloom,
                wantDofDepth = wantDofDepth,
                depthTexUnsupported = depthTexUnsupported,
                preferHdrColorTarget = wantHdrColorTarget,
            )
        if (!plan.allocateSceneFbo || quadVbo == 0) {
            destroyFbos()
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return false
        }
        val needSceneRealloc =
            needsSceneFboReallocation(
                hasSceneFbo = sceneFbo != 0,
                allocatedWidth = fboWidth,
                allocatedHeight = fboHeight,
                allocatedHdrRequested = allocatedHdrRequested,
                depthTexAllocated = depthTexAllocated,
                plan = plan,
            )
        if (needSceneRealloc) {
            if (!allocateFbos(
                    width = plan.sceneWidth,
                    height = plan.sceneHeight,
                    wantBloom = plan.allocateBloomFbos,
                    wantDepthTex = plan.allocateDepthTexture,
                    wantHdrColorTarget = plan.preferHdrColorTarget,
                )
            ) {
                destroyFbos()
                fboBroken = true
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                return false
            }
        } else {
            val halfW = (fboWidth / 2).coerceAtLeast(1)
            val halfH = (fboHeight / 2).coerceAtLeast(1)
            if (plan.allocateBloomFbos && !bloomFbosAllocated) {
                if (!allocateBloomFbos(halfW, halfH, activeColorTarget)) {
                    destroyFbos()
                    fboBroken = true
                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                    return false
                }
            } else if (!plan.allocateBloomFbos && bloomFbosAllocated) {
                destroyBloomFbos()
            }
            if (plan.allocateDofFbos && depthTexAllocated && (dofFboA == 0 || dofFboB == 0)) {
                if (!allocateDofFbos(halfW, halfH)) {
                    destroyDofFbos()
                    depthTexUnsupported = true
                    depthTexAllocated = false
                }
            } else if (!plan.allocateDofFbos && (dofFboA != 0 || dofFboB != 0)) {
                destroyDofFbos()
            }
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sceneFbo)
        activeOffscreen = true
        return true
    }

    /**
     * Finish the offscreen ES 3.0 scaled-scene pass when post-processing is inactive by linearly
     * upscaling `sceneFbo` onto default framebuffer `0` at full native [viewportWidth] x
     * [viewportHeight], then restoring the default framebuffer and native viewport for HUD drawing.
     */
    fun finishAndBlitToDefault(
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        if (!activeOffscreen) return
        activeOffscreen = false
        val dstW = viewportWidth.coerceAtLeast(1)
        val dstH = viewportHeight.coerceAtLeast(1)
        if (!isEs3 || sceneFbo == 0 || fboWidth <= 0 || fboHeight <= 0) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, dstW, dstH)
            return
        }
        // Discard sceneFbo depth before switching away from sceneFbo so TBDR GPUs skip depth writeback.
        invalidateFramebuffer(
            GLES20.GL_FRAMEBUFFER,
            GlesFramebufferInvalidationPolicy.scenePreBlitAttachments(isEs3),
        )
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, sceneFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glBlitFramebuffer(
            0,
            0,
            fboWidth,
            fboHeight,
            0,
            0,
            dstW,
            dstH,
            GLES20.GL_COLOR_BUFFER_BIT,
            GLES20.GL_LINEAR,
        )
        // Discard sceneFbo color on GL_READ_FRAMEBUFFER now that the blit has consumed it.
        invalidateFramebuffer(
            GLES30.GL_READ_FRAMEBUFFER,
            GlesFramebufferInvalidationPolicy.scenePostBlitAttachments(isEs3),
        )
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, dstW, dstH)
    }

    /**
     * Draw additive crepuscular sun & moon god rays over the rendered 3D world (works on both
     * ES 3.0 offscreen FBO and ES 2.0 default framebuffer).
     */
    fun drawGodRays(
        program: GlesProgram?,
        frame: AuroraAtmosphereFrame,
        timeSeconds: Float,
        aspect: Float,
        linearOutput: Boolean = false,
    ) {
        if (program == null || quadVbo == 0 || frame.godRaysStrength <= 0.004f) return
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)

        program.use()
        GLES20.glUniform2f(program.uniform("uSunScreenPos"), frame.sunScreenU, frame.sunScreenV)
        GLES20.glUniform3fv(program.uniform("uRayColor"), 1, frame.godRaysColor, 0)
        GLES20.glUniform1f(program.uniform("uRayStrength"), frame.godRaysStrength)
        GLES20.glUniform1f(program.uniform("uTime"), timeSeconds)
        GLES20.glUniform1f(program.uniform("uAspect"), aspect.coerceIn(0.35f, 4.0f))
        val linearOutLoc = program.uniform("uLinearOutput")
        if (linearOutLoc >= 0) {
            GLES20.glUniform1f(linearOutLoc, if (linearOutput) 1f else 0f)
        }

        drawQuad(program)

        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    /**
     * Finish the offscreen ES 3.0 scene pass, run optional half-resolution bloom extract+blur and
     * depth-driven separable DoF bokeh blur, and composite the graded result to the default framebuffer (`0`).
     */
    fun finishAndComposite(
        program: GlesProgram?,
        viewportWidth: Int,
        viewportHeight: Int,
        frame: AuroraAtmosphereFrame,
        grade: ResolvedCinematicGrade = CinematicLook.resolve(CinematicLookSettings.DEFAULT),
        cameraNear: Float = 0.25f,
        cameraFar: Float = 512f,
        cameraTargetDistanceMeters: Float? = null,
    ) {
        if (!activeOffscreen) return
        activeOffscreen = false
        val dstW = viewportWidth.coerceAtLeast(1)
        val dstH = viewportHeight.coerceAtLeast(1)
        if (program == null || quadVbo == 0 || sceneColorTex == 0) {
            glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            glViewport(0, 0, dstW, dstH)
            return
        }
        val uniforms =
            resolveUniforms(
                frame = frame,
                grade = grade,
                isEs3 = isEs3,
                fboBroken = fboBroken,
                depthTexAvailable = isDepthTexReady,
                batterySaverEnabled = false,
                cameraNear = cameraNear,
                cameraFar = cameraFar,
                cameraTargetDistanceMeters = cameraTargetDistanceMeters,
            )
        val halfW = (fboWidth / 2).coerceAtLeast(1)
        val halfH = (fboHeight / 2).coerceAtLeast(1)

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        program.use()

        val uScene = program.uniform("uSceneTex")
        val uBloom = program.uniform("uBloomTex")
        val uDepth = program.uniform("uDepthTex")
        val uDof = program.uniform("uDofTex")
        val uTexel = program.uniform("uTexelSize")
        val uMode = program.uniform("uPassMode")
        val uThresh = program.uniform("uBloomThreshold")
        val uStrength = program.uniform("uBloomStrength")
        val uExp = program.uniform("uExposure")

        val bloomReady = bloomFbosAllocated && bloomFboA != 0 && bloomFboB != 0 && bloomTexA != 0 && bloomTexB != 0
        val runBloom = uniforms.bloomActive && bloomReady

        GLES20.glUniform1f(uThresh, uniforms.bloomThreshold)
        GLES20.glUniform1f(uStrength, if (runBloom) uniforms.bloomStrength else 0f)
        GLES20.glUniform1f(uExp, uniforms.baseExposure)
        GLES20.glUniform1i(program.uniform("uToneMapper"), uniforms.toneMapperId)
        GLES20.glUniform1f(program.uniform("uGradeExposureEv"), uniforms.gradeExposureEv)
        GLES20.glUniform1f(program.uniform("uContrast"), uniforms.contrast)
        GLES20.glUniform1f(program.uniform("uSaturation"), uniforms.saturation)
        GLES20.glUniform2f(program.uniform("uWhiteBalance"), uniforms.temperature, uniforms.tint)
        GLES20.glUniform4fv(program.uniform("uShadowsBalance"), 1, uniforms.shadowsBalance, 0)
        GLES20.glUniform4fv(program.uniform("uMidtonesBalance"), 1, uniforms.midtonesBalance, 0)
        GLES20.glUniform4fv(program.uniform("uHighlightsBalance"), 1, uniforms.highlightsBalance, 0)
        GLES20.glUniform4fv(program.uniform("uThreeWayRanges"), 1, uniforms.threeWayRanges, 0)
        GLES20.glUniform1f(program.uniform("uDofEnabled"), if (uniforms.dofActive) 1f else 0f)
        GLES20.glUniform1f(program.uniform("uDofFocusDistance"), uniforms.dofFocusDistanceMeters)
        GLES20.glUniform1f(program.uniform("uDofCocScale"), uniforms.dofCocScale)
        GLES20.glUniform2f(program.uniform("uCameraNearFar"), uniforms.cameraNear, uniforms.cameraFar)

        // Discard sceneFbo depth before switching framebuffers when DoF will not sample sceneDepthTex.
        invalidateFramebuffer(
            GLES20.GL_FRAMEBUFFER,
            GlesFramebufferInvalidationPolicy.scenePreCompositeAttachments(
                isEs3 = isEs3,
                dofActive = uniforms.dofActive,
            ),
        )
        val transientColor = GlesFramebufferInvalidationPolicy.transientColorAttachments(isEs3)

        if (runBloom) {
            // Pass 0: Bright-pass extract + downsample (sceneColorTex -> bloomFboA)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFboA)
            GLES20.glViewport(0, 0, halfW, halfH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneColorTex)
            GLES20.glUniform1i(uScene, 0)
            GLES20.glUniform1i(uBloom, 0)
            GLES20.glUniform2f(uTexel, 1f / fboWidth.coerceAtLeast(1), 1f / fboHeight.coerceAtLeast(1))
            GLES20.glUniform1i(uMode, 0)
            drawQuad(program)

            // Pass 1a: Horizontal separable bloom blur (bloomTexA -> bloomFboB)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFboB)
            GLES20.glViewport(0, 0, halfW, halfH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTexA)
            GLES20.glUniform2f(uTexel, 1.5f / halfW, 0f)
            GLES20.glUniform1i(uMode, 1)
            drawQuad(program)

            // Pass 1b: Vertical separable bloom blur (bloomTexB -> bloomFboA)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFboA)
            invalidateFramebuffer(GLES20.GL_FRAMEBUFFER, transientColor)
            GLES20.glViewport(0, 0, halfW, halfH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bloomTexB)
            GLES20.glUniform2f(uTexel, 0f, 1.5f / halfH)
            GLES20.glUniform1i(uMode, 1)
            drawQuad(program)

            if (isEs3) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, bloomFboB)
                invalidateFramebuffer(GLES30.GL_READ_FRAMEBUFFER, transientColor)
            }
        }

        if (uniforms.dofActive) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneDepthTex)
            GLES20.glUniform1i(uDepth, 2)

            // Pass 3: Horizontal separable DoF bokeh blur (sceneColorTex -> dofFboA)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dofFboA)
            GLES20.glViewport(0, 0, halfW, halfH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneColorTex)
            GLES20.glUniform1i(uScene, 0)
            GLES20.glUniform2f(uTexel, 1.4f / halfW, 0f)
            GLES20.glUniform1i(uMode, 3)
            drawQuad(program)

            // Pass 4: Vertical separable DoF bokeh blur (dofTexA -> dofFboB)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dofFboB)
            GLES20.glViewport(0, 0, halfW, halfH)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dofTexA)
            GLES20.glUniform1i(uScene, 0)
            GLES20.glUniform2f(uTexel, 0f, 1.4f / halfH)
            GLES20.glUniform1i(uMode, 4)
            drawQuad(program)

            if (isEs3) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, dofFboA)
                invalidateFramebuffer(GLES30.GL_READ_FRAMEBUFFER, transientColor)
            }
        }

        // Pass 2: Final composite + cinematic grading + tone mapping onto default framebuffer (0)
        glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        glViewport(0, 0, dstW, dstH)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneColorTex)
        GLES20.glUniform1i(uScene, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (runBloom) bloomTexA else sceneColorTex)
        GLES20.glUniform1i(uBloom, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (uniforms.dofActive) sceneDepthTex else sceneColorTex)
        GLES20.glUniform1i(uDepth, 2)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (uniforms.dofActive) dofTexB else sceneColorTex)
        GLES20.glUniform1i(uDof, 3)
        GLES20.glUniform2f(uTexel, 1f / dstW, 1f / dstH)
        GLES20.glUniform1i(uMode, 2)
        drawQuad(program)

        if (isEs3) {
            if (runBloom) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, bloomFboA)
                invalidateFramebuffer(GLES30.GL_READ_FRAMEBUFFER, transientColor)
            }
            if (uniforms.dofActive) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, dofFboB)
                invalidateFramebuffer(GLES30.GL_READ_FRAMEBUFFER, transientColor)
            }
            if (sceneFbo != 0) {
                GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, sceneFbo)
                invalidateFramebuffer(
                    GLES30.GL_READ_FRAMEBUFFER,
                    GlesFramebufferInvalidationPolicy.scenePostCompositeAttachments(
                        isEs3 = isEs3,
                        dofActive = uniforms.dofActive,
                    ),
                )
            }
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
        }

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun invalidateFramebuffer(
        target: Int,
        attachments: IntArray,
    ) {
        if (!isEs3 || attachments.isEmpty()) return
        GLES30.glInvalidateFramebuffer(target, attachments.size, attachments, 0)
    }

    private fun drawQuad(program: GlesProgram) {
        val locPos = program.attrib("aPosition")
        val locUv = program.attrib("aUv")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, quadVbo)
        if (locPos >= 0) {
            GLES20.glEnableVertexAttribArray(locPos)
            GLES20.glVertexAttribPointer(locPos, 2, GLES20.GL_FLOAT, false, 16, 0)
        }
        if (locUv >= 0) {
            GLES20.glEnableVertexAttribArray(locUv)
            GLES20.glVertexAttribPointer(locUv, 2, GLES20.GL_FLOAT, false, 16, 8)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (locPos >= 0) GLES20.glDisableVertexAttribArray(locPos)
        if (locUv >= 0) GLES20.glDisableVertexAttribArray(locUv)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun allocateFbos(
        width: Int,
        height: Int,
        wantBloom: Boolean,
        wantDepthTex: Boolean,
        wantHdrColorTarget: Boolean,
    ): Boolean {
        destroyFbos()
        val halfW = (width / 2).coerceAtLeast(1)
        val halfH = (height / 2).coerceAtLeast(1)

        val fbos = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        sceneFbo = fbos[0]
        if (sceneFbo == 0) return false

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sceneFbo)
        var chosenColorSpec: GlesColorTargetSpec? = null
        for (spec in GlesOffscreenFormatPolicy.colorTargetCandidates(isEs3, requireHdr = wantHdrColorTarget)) {
            val candidateTex = createColorTexture(width, height, spec)
            if (candidateTex == 0) continue
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                candidateTex,
                0,
            )
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                sceneColorTex = candidateTex
                chosenColorSpec = spec
                break
            }
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER,
                GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,
                0,
                0,
            )
            GLES20.glDeleteTextures(1, intArrayOf(candidateTex), 0)
        }
        if (sceneColorTex == 0 || chosenColorSpec == null) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return false
        }
        activeColorTarget = chosenColorSpec

        var depthAttached = false
        if (wantDepthTex && isEs3 && !depthTexUnsupported) {
            val depthTex = createDepthTextureEs3(width, height)
            if (depthTex != 0) {
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER,
                    GLES20.GL_DEPTH_ATTACHMENT,
                    GLES20.GL_TEXTURE_2D,
                    depthTex,
                    0,
                )
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    sceneDepthTex = depthTex
                    depthTexAllocated = true
                    depthAttached = true
                } else {
                    GLES20.glFramebufferTexture2D(
                        GLES20.GL_FRAMEBUFFER,
                        GLES20.GL_DEPTH_ATTACHMENT,
                        GLES20.GL_TEXTURE_2D,
                        0,
                        0,
                    )
                    GLES20.glDeleteTextures(1, intArrayOf(depthTex), 0)
                    depthTexUnsupported = true
                    depthTexAllocated = false
                }
            } else {
                depthTexUnsupported = true
                depthTexAllocated = false
            }
        }

        if (!depthAttached) {
            val rbs = IntArray(1)
            GLES20.glGenRenderbuffers(1, rbs, 0)
            sceneDepthRb = rbs[0]
            if (sceneDepthRb == 0) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                return false
            }
            val depthOk =
                GlesOffscreenFormatPolicy.selectDepthRenderbufferFormat(isEs3) { depthFormat ->
                    while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                        // Drain prior GL error state before probing depth renderbuffer precision.
                    }
                    GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, sceneDepthRb)
                    GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, depthFormat, width, height)
                    GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, 0)
                    if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return@selectDepthRenderbufferFormat false
                    GLES20.glFramebufferRenderbuffer(
                        GLES20.GL_FRAMEBUFFER,
                        GLES20.GL_DEPTH_ATTACHMENT,
                        GLES20.GL_RENDERBUFFER,
                        sceneDepthRb,
                    )
                    GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
                } != null
            if (!depthOk) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                return false
            }
        }

        if (wantBloom) {
            if (!allocateBloomFbos(halfW, halfH, chosenColorSpec)) {
                return false
            }
        }

        if (depthTexAllocated) {
            if (!allocateDofFbos(halfW, halfH)) {
                destroyDofFbos()
                depthTexUnsupported = true
                depthTexAllocated = false
            }
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        fboWidth = width
        fboHeight = height
        allocatedHdrRequested = wantHdrColorTarget
        return true
    }

    private fun allocateBloomFbos(
        halfW: Int,
        halfH: Int,
        colorSpec: GlesColorTargetSpec,
    ): Boolean {
        destroyBloomFbos()
        val fbos = IntArray(2)
        GLES20.glGenFramebuffers(2, fbos, 0)
        bloomFboA = fbos[0]
        bloomFboB = fbos[1]
        bloomTexA = createColorTexture(halfW, halfH, colorSpec)
        bloomTexB = createColorTexture(halfW, halfH, colorSpec)
        if (bloomFboA == 0 || bloomFboB == 0 || bloomTexA == 0 || bloomTexB == 0) {
            destroyBloomFbos()
            return false
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFboA)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            bloomTexA,
            0,
        )
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            destroyBloomFbos()
            return false
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bloomFboB)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            bloomTexB,
            0,
        )
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            destroyBloomFbos()
            return false
        }

        bloomFbosAllocated = true
        return true
    }

    private fun allocateDofFbos(
        halfW: Int,
        halfH: Int,
    ): Boolean {
        val fbos = IntArray(2)
        GLES20.glGenFramebuffers(2, fbos, 0)
        dofFboA = fbos[0]
        dofFboB = fbos[1]
        dofTexA = createColorTexture(halfW, halfH, activeColorTarget)
        dofTexB = createColorTexture(halfW, halfH, activeColorTarget)
        if (dofFboA == 0 || dofFboB == 0 || dofTexA == 0 || dofTexB == 0) return false

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dofFboA)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            dofTexA,
            0,
        )
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return false
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dofFboB)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER,
            GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D,
            dofTexB,
            0,
        )
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            return false
        }
        return true
    }

    private fun createDepthTextureEs3(
        width: Int,
        height: Int,
    ): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val tex = ids[0]
        if (tex == 0) return 0
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
            // Drain prior GL error state before probing depth-texture internal format support.
        }
        GLES30.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES30.GL_DEPTH_COMPONENT24,
            width,
            height,
            0,
            GLES20.GL_DEPTH_COMPONENT,
            GLES20.GL_UNSIGNED_INT,
            null,
        )
        if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_DEPTH_COMPONENT16,
                width,
                height,
                0,
                GLES20.GL_DEPTH_COMPONENT,
                GLES20.GL_UNSIGNED_SHORT,
                null,
            )
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
                return 0
            }
        }
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES20.GL_NONE)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return tex
    }

    private fun createColorTexture(
        width: Int,
        height: Int,
        spec: GlesColorTargetSpec = activeColorTarget,
    ): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val tex = ids[0]
        if (tex == 0) return 0
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
            // Drain prior GL error state before probing color attachment format support.
        }
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            spec.internalFormat,
            width,
            height,
            0,
            spec.format,
            spec.type,
            null,
        )
        val failed = GLES20.glGetError() != GLES20.GL_NO_ERROR
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        if (failed) {
            GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
            return 0
        }
        return tex
    }

    private fun destroyBloomFbos() {
        val fbos = intArrayOf(bloomFboA, bloomFboB).filter { it != 0 }.toIntArray()
        if (fbos.isNotEmpty()) GLES20.glDeleteFramebuffers(fbos.size, fbos, 0)
        val texs = intArrayOf(bloomTexA, bloomTexB).filter { it != 0 }.toIntArray()
        if (texs.isNotEmpty()) GLES20.glDeleteTextures(texs.size, texs, 0)
        bloomFboA = 0
        bloomFboB = 0
        bloomTexA = 0
        bloomTexB = 0
        bloomFbosAllocated = false
    }

    private fun destroyDofFbos() {
        val fbos = intArrayOf(dofFboA, dofFboB).filter { it != 0 }.toIntArray()
        if (fbos.isNotEmpty()) GLES20.glDeleteFramebuffers(fbos.size, fbos, 0)
        val texs = intArrayOf(dofTexA, dofTexB).filter { it != 0 }.toIntArray()
        if (texs.isNotEmpty()) GLES20.glDeleteTextures(texs.size, texs, 0)
        dofFboA = 0
        dofFboB = 0
        dofTexA = 0
        dofTexB = 0
    }

    /**
     * Release all offscreen scene, bloom, and DoF framebuffers and textures to reclaim VRAM
     * while keeping [quadVbo] alive for lazy reallocation on the next offscreen [beginScenePass].
     * Must be called while the EGL context is current.
     */
    fun releaseTargets() {
        destroyFbos()
    }

    private fun destroyFbos() {
        destroyBloomFbos()
        destroyDofFbos()
        if (sceneFbo != 0) GLES20.glDeleteFramebuffers(1, intArrayOf(sceneFbo), 0)
        val texs = intArrayOf(sceneColorTex, sceneDepthTex).filter { it != 0 }.toIntArray()
        if (texs.isNotEmpty()) GLES20.glDeleteTextures(texs.size, texs, 0)
        if (sceneDepthRb != 0) GLES20.glDeleteRenderbuffers(1, intArrayOf(sceneDepthRb), 0)
        sceneFbo = 0
        sceneColorTex = 0
        sceneDepthTex = 0
        sceneDepthRb = 0
        depthTexAllocated = false
        allocatedHdrRequested = false
        activeOffscreen = false
        fboWidth = 0
        fboHeight = 0
    }

    fun destroy() {
        destroyFbos()
        if (quadVbo != 0) {
            GLES20.glDeleteBuffers(1, intArrayOf(quadVbo), 0)
            quadVbo = 0
        }
    }

    companion object {
        const val TONE_MAPPER_NEUTRAL: Int = 0
        const val TONE_MAPPER_ACES: Int = 1
        const val TONE_MAPPER_FILMIC: Int = 2
        const val TONE_MAPPER_LINEAR: Int = 3
        const val TONE_MAPPER_AGX: Int = 4
        const val TONE_MAPPER_AGX_PUNCHY: Int = 5
        const val TONE_MAPPER_AGX_GOLDEN: Int = 6
        const val TONE_MAPPER_PBR_NEUTRAL: Int = 7

        fun toneMapperId(curve: ToneMapperCurve): Int = when (curve) {
            ToneMapperCurve.NEUTRAL -> TONE_MAPPER_NEUTRAL
            ToneMapperCurve.ACES -> TONE_MAPPER_ACES
            ToneMapperCurve.FILMIC -> TONE_MAPPER_FILMIC
            ToneMapperCurve.LINEAR -> TONE_MAPPER_LINEAR
            ToneMapperCurve.AGX -> TONE_MAPPER_AGX
            ToneMapperCurve.AGX_PUNCHY -> TONE_MAPPER_AGX_PUNCHY
            ToneMapperCurve.AGX_GOLDEN -> TONE_MAPPER_AGX_GOLDEN
            ToneMapperCurve.PBR_NEUTRAL -> TONE_MAPPER_PBR_NEUTRAL
        }

        fun resolveSceneColorSpace(usePostComposite: Boolean): GlesSceneColorSpaceMode = GlesSceneColorSpaceMode(
            linearOutput = usePostComposite,
            directToneMap = !usePostComposite,
            linearOutputUniform = if (usePostComposite) 1f else 0f,
            toneMapEnabledUniform = if (usePostComposite) 0f else 1f,
        )

        fun needsSceneFboReallocation(
            hasSceneFbo: Boolean,
            allocatedWidth: Int,
            allocatedHeight: Int,
            allocatedHdrRequested: Boolean,
            depthTexAllocated: Boolean,
            plan: GlesOffscreenAllocationPlan,
        ): Boolean = !hasSceneFbo ||
            plan.sceneWidth != allocatedWidth ||
            plan.sceneHeight != allocatedHeight ||
            plan.preferHdrColorTarget != allocatedHdrRequested ||
            (plan.allocateDepthTexture && !depthTexAllocated)

        fun resolveAllocationPlan(
            isEs3: Boolean,
            fboBroken: Boolean,
            sceneWidth: Int,
            sceneHeight: Int,
            wantOffscreenScene: Boolean,
            wantBloom: Boolean,
            wantDofDepth: Boolean,
            depthTexUnsupported: Boolean = false,
            preferHdrColorTarget: Boolean = true,
        ): GlesOffscreenAllocationPlan {
            val canAllocate = isEs3 && !fboBroken && wantOffscreenScene && sceneWidth >= 16 && sceneHeight >= 16
            if (!canAllocate) {
                return GlesOffscreenAllocationPlan(
                    allocateSceneFbo = false,
                    allocateBloomFbos = false,
                    allocateDofFbos = false,
                    allocateDepthTexture = false,
                    sceneWidth = sceneWidth.coerceAtLeast(0),
                    sceneHeight = sceneHeight.coerceAtLeast(0),
                    preferHdrColorTarget = false,
                )
            }
            val needDepthTex = wantDofDepth && !depthTexUnsupported
            return GlesOffscreenAllocationPlan(
                allocateSceneFbo = true,
                allocateBloomFbos = wantBloom,
                allocateDofFbos = needDepthTex,
                allocateDepthTexture = needDepthTex,
                sceneWidth = sceneWidth,
                sceneHeight = sceneHeight,
                preferHdrColorTarget = preferHdrColorTarget || wantBloom || needDepthTex,
            )
        }

        fun resolveUniforms(
            frame: AuroraAtmosphereFrame,
            grade: ResolvedCinematicGrade,
            isEs3: Boolean,
            fboBroken: Boolean = false,
            depthTexAvailable: Boolean = isEs3 && !fboBroken,
            batterySaverEnabled: Boolean = false,
            cameraNear: Float = 0.25f,
            cameraFar: Float = 512f,
            cameraTargetDistanceMeters: Float? = null,
        ): GlesPostProcessUniforms {
            val offscreen = isEs3 && !fboBroken && !batterySaverEnabled && (frame.bloomEnabled || grade.active)
            val bloomActive = offscreen && frame.bloomEnabled
            val dofActive = offscreen && grade.dofEnabled && depthTexAvailable
            val resolvedFocusDistanceMeters = if (dofActive) {
                CinematicLook.resolveLiveDofFocusDistanceMeters(grade, cameraTargetDistanceMeters)
            } else {
                grade.dofFocusDistanceMeters
            }
            val threeWay = CinematicLook.threeWayWeights(grade)
            return GlesPostProcessUniforms(
                offscreenEnabled = offscreen,
                bloomActive = bloomActive,
                bloomThreshold = frame.bloomThreshold,
                bloomStrength = if (bloomActive) frame.bloomStrength else 0f,
                baseExposure = frame.exposure,
                toneMapperId = toneMapperId(grade.toneMapper),
                gradeExposureEv = grade.exposureEv,
                contrast = grade.contrast,
                saturation = grade.saturation,
                temperature = grade.temperature,
                tint = grade.tint,
                shadowsBalance = threeWay.shadows,
                midtonesBalance = threeWay.midtones,
                highlightsBalance = threeWay.highlights,
                threeWayRanges = threeWay.ranges,
                dofActive = dofActive,
                dofFocusDistanceMeters = resolvedFocusDistanceMeters,
                dofCocScale = grade.dofCocScale,
                cameraNear = cameraNear.coerceAtLeast(0.05f),
                cameraFar = cameraFar.coerceAtLeast(cameraNear + 1f),
            )
        }
    }
}
