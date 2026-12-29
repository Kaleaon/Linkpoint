package app.linkpoint.core

import app.linkpoint.core.env.DynamicCubemap
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FilamentPowerLoadPolicy
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.LocalProbeCaptureScheduler
import app.linkpoint.core.scene.MatFileParser
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PlanarMirrorBindingState
import app.linkpoint.core.scene.PlanarMirrorMath
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ReflectionProbeEvaluator
import app.linkpoint.core.scene.ReflectionProbeParams
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import kotlin.math.sqrt

class PlanarMirrorAndLocalProbeTest {
    private fun prim(
        localId: Long,
        pos: Vec3,
        scale: Vec3,
        rot: Quat = Quat.IDENTITY,
        probe: ReflectionProbeParams? = null,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        pcode = PCode.PRIM,
        position = pos,
        rotation = rot,
        scale = scale,
        params = PrimParams(),
        reflectionProbe = probe,
    )

    @Test
    fun findEnclosingProbeExcludesMirrorsWhenRequested() {
        val scene = SceneStore().apply {
            putForTest(
                prim(
                    localId = 10L,
                    pos = Vec3(100f, 100f, 25f),
                    scale = Vec3(10f, 10f, 6f),
                    probe = ReflectionProbeParams(ambiance = 0.2f, isBox = true, isMirror = false),
                ),
            )
            putForTest(
                prim(
                    localId = 11L,
                    pos = Vec3(100f, 100f, 25f),
                    scale = Vec3(2f, 2f, 2f),
                    probe = ReflectionProbeParams(ambiance = 0.0f, isBox = true, isMirror = true),
                ),
            )
        }
        val withMirrors = ReflectionProbeEvaluator.findEnclosingProbe(scene, 100f, 100f, 25f, includeMirrors = true)
        assertEquals(11L, withMirrors?.localId)

        val nonMirror = ReflectionProbeEvaluator.findEnclosingProbe(scene, 100f, 100f, 25f, includeMirrors = false)
        assertEquals(10L, nonMirror?.localId)
    }

    @Test
    fun mirrorTargetSizeIsHalfResAndCappedAt512PreservingAspect() {
        assertEquals(0 to 0, PlanarMirrorMath.resolveMirrorTargetSize(0, 1080))
        assertEquals(320 to 240, PlanarMirrorMath.resolveMirrorTargetSize(640, 480))
        val (w, h) = PlanarMirrorMath.resolveMirrorTargetSize(2400, 1080)
        assertEquals(512, w)
        assertEquals(230, h)
        val (pw, ph) = PlanarMirrorMath.resolveMirrorTargetSize(1080, 2400)
        assertEquals(230, pw)
        assertEquals(512, ph)
    }

    @Test
    fun mirrorPlaneReflectionMathReflectsPointDirectionAndCameraPose() {
        // Wall mirror at x = 10, normal pointing toward -X (camera at x = 6).
        val planePoint = Vec3(10f, 5f, 2f)
        val planeNormal = PlanarMirrorMath.resolveMirrorPlaneNormal(
            planePoint = planePoint,
            worldRotation = Quat.IDENTITY,
            scale = Vec3(0.05f, 4f, 3f),
            cameraEye = Vec3(6f, 5f, 2f),
        )
        assertEquals(-1f, planeNormal.x, 1e-4f)
        assertEquals(0f, planeNormal.y, 1e-4f)
        assertEquals(0f, planeNormal.z, 1e-4f)

        val pose = CameraPose(
            eye = Vec3(6f, 5f, 2f),
            center = Vec3(10f, 6f, 2.5f),
            up = Vec3(0f, 0f, 1f),
        )
        val reflected = PlanarMirrorMath.reflectCameraPose(pose, planePoint, planeNormal)
        // Eye at x=6 reflects across x=10 to x=14.
        assertEquals(14f, reflected.eye.x, 1e-4f)
        assertEquals(5f, reflected.eye.y, 1e-4f)
        assertEquals(2f, reflected.eye.z, 1e-4f)
        // Center on the plane (x=10) stays on the plane.
        assertEquals(10f, reflected.center.x, 1e-4f)
        assertEquals(6f, reflected.center.y, 1e-4f)
        assertEquals(2.5f, reflected.center.z, 1e-4f)
        // Up vector parallel to mirror stays +Z.
        assertEquals(0f, reflected.up.x, 1e-4f)
        assertEquals(0f, reflected.up.y, 1e-4f)
        assertEquals(1f, reflected.up.z, 1e-4f)
    }

    @Test
    fun findNearestVisibleMirrorSelectsNearestFrustumVisibleMirrorAndIgnoresNonMirrors() {
        val scene = SceneStore().apply {
            // Non-mirror probe right in front of camera -> ignored.
            putForTest(
                prim(
                    localId = 100L,
                    pos = Vec3(10f, 0f, 2f),
                    scale = Vec3(4f, 4f, 4f),
                    probe = ReflectionProbeParams(isBox = true, isMirror = false),
                ),
            )
            // Mirror behind camera -> frustum culled.
            putForTest(
                prim(
                    localId = 101L,
                    pos = Vec3(-5f, 0f, 2f),
                    scale = Vec3(0.05f, 2f, 2f),
                    probe = ReflectionProbeParams(isBox = true, isMirror = true),
                ),
            )
            // Farther visible mirror.
            putForTest(
                prim(
                    localId = 102L,
                    pos = Vec3(30f, 0f, 2f),
                    scale = Vec3(0.05f, 2f, 2f),
                    probe = ReflectionProbeParams(isBox = true, isMirror = true),
                ),
            )
            // Nearest visible mirror.
            putForTest(
                prim(
                    localId = 103L,
                    pos = Vec3(12f, 0f, 2f),
                    scale = Vec3(0.05f, 2f, 2f),
                    probe = ReflectionProbeParams(clipDistance = 0.35f, isBox = true, isMirror = true),
                ),
            )
        }
        val pose = CameraPose(
            eye = Vec3(0f, 0f, 2f),
            center = Vec3(10f, 0f, 2f),
            up = Vec3(0f, 0f, 1f),
        )
        val culler = FrustumCuller.fromCamera(pose = pose, aspect = 1.6f, near = 0.1f, far = 128f)
        val mirror = PlanarMirrorMath.findNearestVisibleMirror(
            scene = scene,
            cameraEye = pose.eye,
            drawDistanceMeters = 128f,
            culler = culler,
        )
        assertNotNull(mirror)
        assertEquals(103L, mirror!!.localId)
        assertEquals(0.35f, mirror.clipDistance, 1e-5f)
        assertEquals(-1f, mirror.planeNormal.x, 1e-4f)
    }

    @Test
    fun localProbeSchedulerCapturesSixFacesCachesUpToFourStaticProbesAndRetiresEvicted() {
        val scheduler = LocalProbeCaptureScheduler<String>(maxCachedStaticProbes = 4)

        fun captureFullProbe(localId: Long, structuralVersion: Long = 1L, isDynamic: Boolean = false): String {
            val token = "cubemap_${localId}_v$structuralVersion"
            for (expectedFace in 0 until 6) {
                val action = scheduler.step(
                    probeLocalId = localId,
                    isDynamic = isDynamic,
                    structuralVersion = structuralVersion,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue("Expected CaptureFace for face $expectedFace", action is LocalProbeCaptureScheduler.StepAction.CaptureFace)
                val capture = action as LocalProbeCaptureScheduler.StepAction.CaptureFace
                assertEquals(localId, capture.probeLocalId)
                assertEquals(expectedFace, capture.faceIndex)
                assertEquals(expectedFace == 0, capture.isFirstFace)
                val promoted = scheduler.onFaceRendered(
                    probeLocalId = localId,
                    faceIndex = expectedFace,
                    promotedTexture = if (expectedFace == 5) token else null,
                )
                assertEquals(expectedFace == 5, promoted)
            }
            return token
        }

        // Capture probe 1 over 6 frames.
        val tex1 = captureFullProbe(1L)
        assertSame(tex1, scheduler.readyTextureFor(1L))
        assertEquals(1, scheduler.cachedCount)

        // Static probe stays Idle when structuralVersion is unchanged.
        val idle = scheduler.step(
            probeLocalId = 1L,
            isDynamic = false,
            structuralVersion = 1L,
            moderateLoad = false,
            allowCapture = true,
            allowDynamicRecapture = true,
        )
        assertTrue(idle is LocalProbeCaptureScheduler.StepAction.Idle)
        assertSame(tex1, (idle as LocalProbeCaptureScheduler.StepAction.Idle).readyTexture)

        // Structural version bump triggers recapture and retires the old cubemap safely.
        val tex1v2 = captureFullProbe(1L, structuralVersion = 2L)
        assertSame(tex1v2, scheduler.readyTextureFor(1L))
        assertEquals(listOf(tex1), scheduler.drainRetired())

        // Capture probes 2, 3, 4, and 5 -> LRU cap of 4 evicts least recently used (probe 1).
        val _ = captureFullProbe(2L)
        val _ = captureFullProbe(3L)
        val _ = captureFullProbe(4L)
        assertEquals(4, scheduler.cachedCount)
        assertTrue(scheduler.drainRetired().isEmpty())

        val _ = captureFullProbe(5L)
        assertEquals(4, scheduler.cachedCount)
        assertNull(scheduler.readyTextureFor(1L))
        assertEquals(listOf(tex1v2), scheduler.drainRetired())
    }

    @Test
    fun localProbeSchedulerThrottlesDynamicRecaptureAndPausesWhenConstrained() {
        val scheduler = LocalProbeCaptureScheduler<String>()
        // Initial capture completes in 6 consecutive frames.
        for (face in 0 until 6) {
            val action = scheduler.step(
                probeLocalId = 42L,
                isDynamic = true,
                structuralVersion = 1L,
                moderateLoad = false,
                allowCapture = true,
                allowDynamicRecapture = true,
            )
            assertTrue(action is LocalProbeCaptureScheduler.StepAction.CaptureFace)
            val _ = scheduler.onFaceRendered(42L, face, if (face == 5) "dyn_v1" else null)
        }

        // Dynamic refresh pauses completely when allowDynamicRecapture is false, keeping ready texture.
        val paused = scheduler.step(
            probeLocalId = 42L,
            isDynamic = true,
            structuralVersion = 1L,
            moderateLoad = false,
            allowCapture = true,
            allowDynamicRecapture = false,
        )
        assertTrue(paused is LocalProbeCaptureScheduler.StepAction.Idle)
        assertEquals("dyn_v1", (paused as LocalProbeCaptureScheduler.StepAction.Idle).readyTexture)

        // Under normal load, dynamic recapture throttles to 1 face every 2 frames (2 idle frames then 1 capture).
        val idle1 = scheduler.step(42L, isDynamic = true, structuralVersion = 1L, moderateLoad = false, allowCapture = true, allowDynamicRecapture = true)
        val idle2 = scheduler.step(42L, isDynamic = true, structuralVersion = 1L, moderateLoad = false, allowCapture = true, allowDynamicRecapture = true)
        val cap0 = scheduler.step(42L, isDynamic = true, structuralVersion = 1L, moderateLoad = false, allowCapture = true, allowDynamicRecapture = true)
        assertTrue(idle1 is LocalProbeCaptureScheduler.StepAction.Idle)
        assertTrue(idle2 is LocalProbeCaptureScheduler.StepAction.Idle)
        assertTrue(cap0 is LocalProbeCaptureScheduler.StepAction.CaptureFace)
        assertEquals(0, (cap0 as LocalProbeCaptureScheduler.StepAction.CaptureFace).faceIndex)
        // Double-buffering: previous ready cubemap stays active during staging recapture.
        assertEquals("dyn_v1", cap0.currentReadyTexture)
    }

    @Test
    fun renderTierAndFilamentPolicyGateLocalProbesAndPlanarMirrors() {
        assertFalse(RenderTierPolicy.CONSTRAINED.allowLocalProbeCapture)
        assertFalse(RenderTierPolicy.CONSTRAINED.allowPlanarMirrors)
        assertTrue(RenderTierPolicy.STANDARD.allowLocalProbeCapture)
        assertTrue(RenderTierPolicy.STANDARD.allowPlanarMirrors)
        assertTrue(RenderTierPolicy.HIGH_END.allowLocalProbeCapture)
        assertTrue(RenderTierPolicy.HIGH_END.allowPlanarMirrors)

        val normalPower = FilamentPowerLoadPolicy()
        val thermalPower = FilamentPowerLoadPolicy(thermalThrottling = true)
        val batteryPower = FilamentPowerLoadPolicy(batterySaverEnabled = true)
        val conservePower = FilamentPowerLoadPolicy(conserveMode = true)

        assertTrue(normalPower.allowLocalProbeCapture)
        assertTrue(normalPower.allowPlanarMirrors)
        assertFalse(thermalPower.allowLocalProbeCapture)
        assertFalse(batteryPower.allowPlanarMirrors)
        assertFalse(conservePower.allowDynamicProbeRecapture)

        assertTrue(FilamentRenderPolicy.shouldRunLocalProbeCapture(dynamicSkyIbl = true, deviceTier = DeviceTier.STANDARD, powerPolicy = normalPower))
        assertFalse(FilamentRenderPolicy.shouldRunLocalProbeCapture(dynamicSkyIbl = false, deviceTier = DeviceTier.STANDARD, powerPolicy = normalPower))
        assertFalse(FilamentRenderPolicy.shouldRunLocalProbeCapture(dynamicSkyIbl = true, deviceTier = DeviceTier.CONSTRAINED, powerPolicy = normalPower))
        assertFalse(FilamentRenderPolicy.shouldRunLocalProbeCapture(dynamicSkyIbl = true, deviceTier = DeviceTier.STANDARD, powerPolicy = thermalPower))
        assertFalse(
            FilamentRenderPolicy.shouldRunLocalProbeCapture(
                dynamicSkyIbl = true,
                deviceTier = DeviceTier.STANDARD,
                powerPolicy = normalPower,
                allowLocalProbeCapture = false,
            ),
        )
        assertTrue(FilamentRenderPolicy.shouldReleaseLocalProbeTargets(dynamicSkyIbl = true, deviceTier = DeviceTier.STANDARD, powerPolicy = batteryPower))
        assertTrue(
            FilamentRenderPolicy.shouldReleaseLocalProbeTargets(
                dynamicSkyIbl = true,
                deviceTier = DeviceTier.STANDARD,
                powerPolicy = normalPower,
                allowLocalProbeCapture = false,
            ),
        )

        assertTrue(FilamentRenderPolicy.shouldRunPlanarMirrorPass(shadowDetail = 2, deviceTier = DeviceTier.STANDARD, powerPolicy = normalPower))
        assertFalse(FilamentRenderPolicy.shouldRunPlanarMirrorPass(shadowDetail = 0, deviceTier = DeviceTier.STANDARD, powerPolicy = normalPower))
        assertFalse(FilamentRenderPolicy.shouldRunPlanarMirrorPass(shadowDetail = 2, deviceTier = DeviceTier.CONSTRAINED, powerPolicy = normalPower))
        assertFalse(FilamentRenderPolicy.shouldRunPlanarMirrorPass(shadowDetail = 2, deviceTier = DeviceTier.STANDARD, powerPolicy = conservePower))
        assertFalse(
            FilamentRenderPolicy.shouldRunPlanarMirrorPass(
                shadowDetail = 2,
                deviceTier = DeviceTier.STANDARD,
                powerPolicy = normalPower,
                allowPlanarMirrors = false,
            ),
        )
        assertTrue(FilamentRenderPolicy.shouldReleasePlanarMirrorTarget(shadowDetail = 2, deviceTier = DeviceTier.STANDARD, powerPolicy = thermalPower))
        assertTrue(
            FilamentRenderPolicy.shouldReleasePlanarMirrorTarget(
                shadowDetail = 2,
                deviceTier = DeviceTier.STANDARD,
                powerPolicy = normalPower,
                allowPlanarMirrors = false,
            ),
        )

        // Stationary camera reuses cached mirror target until PLANAR_MIRROR_MAX_STALE_FRAMES.
        val pose = CameraPose(eye = Vec3(0f, 0f, 2f), center = Vec3(5f, 0f, 2f), up = Vec3(0f, 0f, 1f))
        assertFalse(
            FilamentRenderPolicy.shouldRedrawPlanarMirrorPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 3,
                previousMirrorLocalId = 7L,
                currentMirrorLocalId = 7L,
                previousPose = pose,
                currentPose = pose,
                structuralVersionChanged = false,
                moderateLoad = false,
            ),
        )
        // Moving camera triggers redraw.
        val movedPose = pose.copy(eye = Vec3(0.2f, 0f, 2f))
        assertTrue(
            FilamentRenderPolicy.shouldRedrawPlanarMirrorPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 1,
                previousMirrorLocalId = 7L,
                currentMirrorLocalId = 7L,
                previousPose = pose,
                currentPose = movedPose,
                structuralVersionChanged = false,
                moderateLoad = false,
            ),
        )
        // Switching mirrors forces immediate redraw.
        assertTrue(
            FilamentRenderPolicy.shouldRedrawPlanarMirrorPass(
                hasValidTarget = true,
                wasActivePreviousFrame = true,
                framesSinceLastRedraw = 0,
                previousMirrorLocalId = 7L,
                currentMirrorLocalId = 8L,
                previousPose = pose,
                currentPose = pose,
            ),
        )
    }

    @Test
    fun localProbeGgxMipRoughnessAndTexelCountsMatchDynamicCubemap() {
        val baseSize = DynamicCubemap.BASE_SIZE
        val levels = DynamicCubemap.levelsFor(baseSize)
        assertEquals(64, baseSize)
        assertEquals(7, levels)

        var mips1To6TexelsPerFace = 0
        for (level in 0 until levels) {
            val expectedRoughness = level.toFloat() / (levels - 1).toFloat()
            val actualRoughness = DynamicCubemap.ggxPerceptualRoughnessForLevel(level, levels)
            assertEquals(expectedRoughness, actualRoughness, 1e-6f)
            assertEquals(expectedRoughness * expectedRoughness, DynamicCubemap.ggxAlphaForLevel(level, levels), 1e-6f)

            val mipSize = DynamicCubemap.mipSizeForLevel(baseSize, level)
            assertEquals(baseSize shr level, mipSize)
            if (level >= 1) {
                mips1To6TexelsPerFace += mipSize * mipSize
            }
        }
        // Levels 1..6: 32^2 + 16^2 + 8^2 + 4^2 + 2^2 + 1^2 = 1,365 texels/face * 6 faces = 8,190 texels total.
        assertEquals(8_190, mips1To6TexelsPerFace * DynamicCubemap.FACE_COUNT)

        // Verify sample count schedule matches DynamicCubemap's GGX importance sampling table.
        assertEquals(1, DynamicCubemap.ggxSampleCountForLevel(0))
        assertEquals(16, DynamicCubemap.ggxSampleCountForLevel(1))
        assertEquals(32, DynamicCubemap.ggxSampleCountForLevel(2))
        assertEquals(32, DynamicCubemap.ggxSampleCountForLevel(3))
        assertEquals(64, DynamicCubemap.ggxSampleCountForLevel(4))
        assertEquals(64, DynamicCubemap.ggxSampleCountForLevel(5))
        assertEquals(64, DynamicCubemap.ggxSampleCountForLevel(6))
    }

    @Test
    fun probeGgxPrefilterMaterialParsesForMobileMaterialCompiler() {
        val candidates = listOf(
            File("materials/probe_ggx_prefilter.mat"),
            File("../materials/probe_ggx_prefilter.mat"),
        )
        val matFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate materials/probe_ggx_prefilter.mat from ${File(".").absolutePath}")
        val parsed = MatFileParser.parse(matFile.readText())
        assertEquals("probe_ggx_prefilter", parsed.name)
        assertEquals("unlit", parsed.shadingModel)
        assertEquals("opaque", parsed.blending)
        assertEquals("device", parsed.vertexDomain)
        assertEquals("none", parsed.culling)
        assertEquals(false, parsed.depthWrite)
        assertFalse(parsed.depthCulling)
        assertEquals(listOf("ndc"), parsed.variables)
        val paramNames = parsed.parameters.map { it.name }.toSet()
        assertTrue("uSourceCubemap" in paramNames)
        assertTrue("uRoughness" in paramNames)
        assertTrue("uFaceIndex" in paramNames)
        assertTrue("uSourceResolution" in paramNames)
        assertTrue("uMaxMipLevel" in paramNames)
        assertTrue("uSampleCount" in paramNames)
        assertTrue("uMipLevel" in paramNames)
        assertNotNull(parsed.vertexCode)
        assertTrue(parsed.fragmentCode.contains("textureLod(materialParams_uSourceCubemap"))
    }

    private fun projectWorldPoint(
        pose: CameraPose,
        projection: DoubleArray,
        point: Vec3,
    ): DoubleArray {
        var fx = pose.center.x.toDouble() - pose.eye.x.toDouble()
        var fy = pose.center.y.toDouble() - pose.eye.y.toDouble()
        var fz = pose.center.z.toDouble() - pose.eye.z.toDouble()
        val fLen = sqrt(fx * fx + fy * fy + fz * fz)
        fx /= fLen
        fy /= fLen
        fz /= fLen

        val upX = pose.up.x.toDouble()
        val upY = pose.up.y.toDouble()
        val upZ = pose.up.z.toDouble()
        var sx = fy * upZ - fz * upY
        var sy = fz * upX - fx * upZ
        var sz = fx * upY - fy * upX
        val sLen = sqrt(sx * sx + sy * sy + sz * sz)
        sx /= sLen
        sy /= sLen
        sz /= sLen

        val ux = sy * fz - sz * fy
        val uy = sz * fx - sx * fz
        val uz = sx * fy - sy * fx

        val dx = point.x.toDouble() - pose.eye.x.toDouble()
        val dy = point.y.toDouble() - pose.eye.y.toDouble()
        val dz = point.z.toDouble() - pose.eye.z.toDouble()

        val vx = sx * dx + sy * dy + sz * dz
        val vy = ux * dx + uy * dy + uz * dz
        val vz = -(fx * dx + fy * dy + fz * dz)

        val cx = projection[0] * vx + projection[4] * vy + projection[8] * vz + projection[12]
        val cy = projection[1] * vx + projection[5] * vy + projection[9] * vz + projection[13]
        val cz = projection[2] * vx + projection[6] * vy + projection[10] * vz + projection[14]
        val cw = projection[3] * vx + projection[7] * vy + projection[11] * vz + projection[15]
        return doubleArrayOf(cx, cy, cz, cw)
    }

    @Test
    fun obliqueProjectionClipsBehindMirrorAndPreservesXyAndWForAxisAlignedAndTiltedMirrors() {
        val standardProj = PlanarMirrorMath.buildPerspectiveProjectionMatrix(
            fovYDegrees = 60.0,
            aspect = 16.0 / 9.0,
            near = 0.1,
            far = 256.0,
        )

        // Case 1: Axis-aligned wall mirror at x = 10, normal = (-1, 0, 0).
        val planePoint = Vec3(10f, 5f, 2f)
        val planeNormal = Vec3(-1f, 0f, 0f)
        val mainPose = CameraPose(
            eye = Vec3(6f, 5f, 2f),
            center = Vec3(10f, 6f, 2.5f),
            up = Vec3(0f, 0f, 1f),
        )
        val reflected = PlanarMirrorMath.reflectCameraPose(mainPose, planePoint, planeNormal)
        val oblique = PlanarMirrorMath.buildObliqueProjectionMatrix(
            reflectedPose = reflected,
            planePoint = planePoint,
            planeNormal = planeNormal,
            standardProjection = standardProj,
        )
        assertNotNull("Expected valid oblique projection for front-facing mirror", oblique)
        val obliqueMat = oblique!!

        // Rows 1, 2, and 4 must remain bit-identical so uMirrorMatrix XY/W projection is unchanged.
        for (col in 0 until 4) {
            assertEquals(standardProj[col * 4], obliqueMat[col * 4], 0.0)
            assertEquals(standardProj[col * 4 + 1], obliqueMat[col * 4 + 1], 0.0)
            assertEquals(standardProj[col * 4 + 3], obliqueMat[col * 4 + 3], 0.0)
        }

        val onPlanePoints = listOf(
            Vec3(10f, 5f, 2f),
            Vec3(10f, 7f, 3f),
            Vec3(10f, 3.5f, 1.2f),
        )
        for (pt in onPlanePoints) {
            val stdClip = projectWorldPoint(reflected, standardProj, pt)
            val oblClip = projectWorldPoint(reflected, obliqueMat, pt)
            assertEquals("clip.x must match standard perspective", stdClip[0], oblClip[0], 1e-9)
            assertEquals("clip.y must match standard perspective", stdClip[1], oblClip[1], 1e-9)
            assertEquals("clip.w must match standard perspective", stdClip[3], oblClip[3], 1e-9)
            assertEquals("Mirror plane must map to OpenGL near plane (ndc.z == -1)", -1.0, oblClip[2] / oblClip[3], 1e-5)
        }

        // Points behind the mirror (between reflected eye at x=14 and mirror at x=10) must clip (ndc.z < -1).
        val behindMirrorPoints = listOf(Vec3(12f, 5f, 2f), Vec3(10.5f, 6f, 2.5f))
        for (pt in behindMirrorPoints) {
            val oblClip = projectWorldPoint(reflected, obliqueMat, pt)
            assertTrue("Point behind mirror must clip below -1.0", oblClip[2] / oblClip[3] < -1.0)
        }

        // Reflected foreground points in front of the mirror (x < 10) must stay inside (-1, 1).
        val foregroundPoints = listOf(Vec3(7f, 5f, 2f), Vec3(2f, 6f, 3f))
        for (pt in foregroundPoints) {
            val stdClip = projectWorldPoint(reflected, standardProj, pt)
            val oblClip = projectWorldPoint(reflected, obliqueMat, pt)
            val ndcZ = oblClip[2] / oblClip[3]
            assertTrue("Foreground point must stay inside (-1, 1), got $ndcZ", ndcZ > -1.0 && ndcZ < 1.0)
            assertEquals(stdClip[0], oblClip[0], 1e-9)
            assertEquals(stdClip[1], oblClip[1], 1e-9)
            assertEquals(stdClip[3], oblClip[3], 1e-9)
        }

        // Case 2: Tilted mirror plane (non-axis-aligned normal).
        val tiltedPoint = Vec3(12f, 8f, 3f)
        val tiltedNormal = Vec3(-0.7f, -0.6f, 0.38729833f).normalized()
        val tiltedMainPose = CameraPose(
            eye = tiltedPoint + tiltedNormal * 5f + Vec3(0.5f, -0.4f, 0.2f),
            center = tiltedPoint + Vec3(0.2f, 0.3f, -0.1f),
            up = Vec3(0f, 0f, 1f),
        )
        val tiltedReflected = PlanarMirrorMath.reflectCameraPose(tiltedMainPose, tiltedPoint, tiltedNormal)
        val tiltedOblique = PlanarMirrorMath.buildObliqueProjectionMatrix(
            reflectedPose = tiltedReflected,
            planePoint = tiltedPoint,
            planeNormal = tiltedNormal,
            standardProjection = standardProj,
        )
        assertNotNull("Expected valid oblique projection for tilted mirror", tiltedOblique)
        val tiltedMat = tiltedOblique!!
        val onTilted = projectWorldPoint(tiltedReflected, tiltedMat, tiltedPoint)
        assertEquals(-1.0, onTilted[2] / onTilted[3], 1e-5)
        val behindTilted = projectWorldPoint(tiltedReflected, tiltedMat, tiltedPoint - tiltedNormal * 1.5f)
        assertTrue("Point behind tilted mirror must clip", behindTilted[2] / behindTilted[3] < -1.0)
        val inFrontTilted = projectWorldPoint(tiltedReflected, tiltedMat, tiltedPoint + tiltedNormal * 3.0f)
        val inFrontNdcZ = inFrontTilted[2] / inFrontTilted[3]
        assertTrue("Point in front of tilted mirror must remain visible", inFrontNdcZ > -1.0 && inFrontNdcZ < 1.0)
    }

    @Test
    fun obliqueProjectionReturnsNullOnGrazingAnglesAndDegeneratePlanes() {
        val standardProj = PlanarMirrorMath.buildPerspectiveProjectionMatrix(
            fovYDegrees = 60.0,
            aspect = 16.0 / 9.0,
            near = 0.1,
            far = 256.0,
        )
        val planePoint = Vec3(10f, 5f, 2f)
        val planeNormal = Vec3(-1f, 0f, 0f)

        // Grazing angle: view ray nearly parallel to mirror plane (~0.5 deg).
        val grazingMain = CameraPose(
            eye = Vec3(6f, 5f, 2f),
            center = Vec3(6.05f, 15f, 2f),
            up = Vec3(0f, 0f, 1f),
        )
        val grazingReflected = PlanarMirrorMath.reflectCameraPose(grazingMain, planePoint, planeNormal)
        assertNull(
            "Grazing view ray nearly parallel to mirror must fall back cleanly",
            PlanarMirrorMath.buildObliqueProjectionMatrix(grazingReflected, planePoint, planeNormal, standardProj),
        )

        // Camera looking away from mirror plane.
        val awayMain = CameraPose(
            eye = Vec3(6f, 5f, 2f),
            center = Vec3(1f, 5f, 2f),
            up = Vec3(0f, 0f, 1f),
        )
        val awayReflected = PlanarMirrorMath.reflectCameraPose(awayMain, planePoint, planeNormal)
        assertNull(
            "Mirror behind reflected view direction must fall back cleanly",
            PlanarMirrorMath.buildObliqueProjectionMatrix(awayReflected, planePoint, planeNormal, standardProj),
        )

        // Reflected eye lying directly on the mirror plane.
        val onPlanePose = CameraPose(
            eye = planePoint,
            center = Vec3(6f, 5f, 2f),
            up = Vec3(0f, 0f, 1f),
        )
        assertNull(
            "Eye on mirror plane must fall back cleanly",
            PlanarMirrorMath.buildObliqueProjectionMatrix(onPlanePose, planePoint, planeNormal, standardProj),
        )

        // Zero normal vector.
        val validReflected = PlanarMirrorMath.reflectCameraPose(
            CameraPose(eye = Vec3(6f, 5f, 2f), center = Vec3(10f, 5f, 2f), up = Vec3(0f, 0f, 1f)),
            planePoint,
            planeNormal,
        )
        assertNull(
            "Degenerate zero plane normal must fall back cleanly",
            PlanarMirrorMath.buildObliqueProjectionMatrix(validReflected, planePoint, Vec3(0f, 0f, 0f), standardProj),
        )
    }

    @Test
    fun planarMirrorBindingStateScopesReflectionToActiveMirrorAndHandlesRetirement() {
        val state = PlanarMirrorBindingState<String>()
        val matA = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
        val matB = FloatArray(16) { if (it % 5 == 0) 2f else 0f }

        assertFalse(state.hasBoundMirror)
        assertFalse(state.isActiveFor(101L))
        assertFalse(state.isActiveFor(102L))

        // Bind mirror 101 -> only 101 is active; secondary mirror 102 stays on glossy IBL fallback.
        assertTrue(state.update(texture = "mirrorTex", mirrorMatrix = matA, activeMirrorLocalId = 101L, strength = 1f))
        assertTrue(state.hasBoundMirror)
        assertTrue(state.isActiveFor(101L))
        assertFalse(state.isActiveFor(102L))

        // Identical update is a no-op.
        assertFalse(state.update(texture = "mirrorTex", mirrorMatrix = matA, activeMirrorLocalId = 101L, strength = 1f))

        // User moves closer to mirror 102 -> active reflection transfers cleanly to 102, 101 reverts to IBL.
        assertTrue(state.update(texture = "mirrorTex", mirrorMatrix = matB, activeMirrorLocalId = 102L, strength = 1f))
        assertTrue(state.hasBoundMirror)
        assertFalse(state.isActiveFor(101L))
        assertTrue(state.isActiveFor(102L))

        // Retiring non-active mirror 101 does not disturb active mirror 102.
        state.onMirrorRetired(101L)
        assertTrue(state.hasBoundMirror)
        assertTrue(state.isActiveFor(102L))

        // Retiring active mirror 102 clears active binding so next frame redraws cleanly.
        state.onMirrorRetired(102L)
        assertFalse(state.hasBoundMirror)
        assertNull(state.activeMirrorLocalId)
        assertFalse(state.isActiveFor(102L))

        // Re-binding and then unbinding with null texture or null localId unbinds all mirrors.
        assertTrue(state.update(texture = "mirrorTex", mirrorMatrix = matA, activeMirrorLocalId = 103L))
        assertTrue(state.isActiveFor(103L))
        assertTrue(state.update(texture = null, mirrorMatrix = null, activeMirrorLocalId = null))
        assertFalse(state.hasBoundMirror)
        assertFalse(state.isActiveFor(103L))
    }

    @Test
    fun localProbeSchedulerAmortizesSixCaptureFramesAndSevenPrefilterFramesWithLruEviction() {
        val scheduler = LocalProbeCaptureScheduler<String>(
            maxCachedStaticProbes = 2,
            prefilterMipLevels = 7,
        )

        fun captureAndPrefilter(localId: Long, structuralVersion: Long = 1L, expectedPrevReady: String? = null): String {
            val token = "prefiltered_${localId}_v$structuralVersion"
            for (face in 0 until LocalProbeCaptureScheduler.FACE_COUNT) {
                val action = scheduler.step(
                    probeLocalId = localId,
                    isDynamic = false,
                    structuralVersion = structuralVersion,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue("Expected CaptureFace for face $face", action is LocalProbeCaptureScheduler.StepAction.CaptureFace)
                val cap = action as LocalProbeCaptureScheduler.StepAction.CaptureFace
                assertEquals(localId, cap.probeLocalId)
                assertEquals(face, cap.faceIndex)
                assertEquals(face == 0, cap.isFirstFace)
                assertSame(expectedPrevReady, cap.currentReadyTexture)
                assertFalse(scheduler.onFaceRendered(localId, face, promotedTexture = null))
            }
            assertEquals(LocalProbeCaptureScheduler.StagingPhase.PREFILTERING, scheduler.stagingPhase)
            assertEquals(localId, scheduler.stagingProbeLocalId)
            assertEquals(0, scheduler.nextPrefilterMipLevel)

            for (mip in 0 until LocalProbeCaptureScheduler.PREFILTER_MIP_LEVELS) {
                val action = scheduler.step(
                    probeLocalId = localId,
                    isDynamic = false,
                    structuralVersion = structuralVersion,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue("Expected PrefilterMip for mip $mip", action is LocalProbeCaptureScheduler.StepAction.PrefilterMip)
                val pre = action as LocalProbeCaptureScheduler.StepAction.PrefilterMip
                assertEquals(localId, pre.probeLocalId)
                assertEquals(mip, pre.mipLevel)
                assertEquals(mip == 0, pre.isFirstMip)
                assertEquals(mip == 6, pre.isLastMip)
                assertSame(expectedPrevReady, pre.currentReadyTexture)
                val promoted = scheduler.onPrefilterMipRendered(
                    probeLocalId = localId,
                    mipLevel = mip,
                    promotedTexture = if (pre.isLastMip) token else null,
                )
                assertEquals(pre.isLastMip, promoted)
            }
            assertEquals(LocalProbeCaptureScheduler.StagingPhase.IDLE, scheduler.stagingPhase)
            assertNull(scheduler.stagingProbeLocalId)
            return token
        }

        // Probe 1 completes in 6 capture + 7 prefilter frames.
        val p1 = captureAndPrefilter(1L, structuralVersion = 1L)
        assertSame(p1, scheduler.readyTextureFor(1L))
        assertEquals(1, scheduler.cachedCount)

        // Structural bump recaptures and prefilters while keeping p1 active until mip 6 promotes p1v2.
        val p1v2 = captureAndPrefilter(1L, structuralVersion = 2L, expectedPrevReady = p1)
        assertSame(p1v2, scheduler.readyTextureFor(1L))
        assertEquals(listOf(p1), scheduler.drainRetired())

        // Fill LRU cache (cap = 2) with probe 2, then probe 3 evicts probe 1.
        val p2 = captureAndPrefilter(2L, structuralVersion = 1L)
        assertEquals(2, scheduler.cachedCount)
        assertTrue(scheduler.drainRetired().isEmpty())

        val p3 = captureAndPrefilter(3L, structuralVersion = 1L)
        assertEquals(2, scheduler.cachedCount)
        assertNull(scheduler.readyTextureFor(1L))
        assertSame(p2, scheduler.readyTextureFor(2L))
        assertSame(p3, scheduler.readyTextureFor(3L))
        assertEquals(listOf(p1v2), scheduler.drainRetired())
    }

    @Test
    fun localProbeSchedulerHandlesMidPrefilterSwitchCancellationAndFallback() {
        val scheduler = LocalProbeCaptureScheduler<String>(
            maxCachedStaticProbes = 4,
            prefilterMipLevels = 7,
        )

        fun advanceToPrefilterMip(localId: Long, targetMip: Int) {
            for (face in 0 until LocalProbeCaptureScheduler.FACE_COUNT) {
                val _ = scheduler.step(localId, isDynamic = false, structuralVersion = 1L, moderateLoad = false, allowCapture = true, allowDynamicRecapture = true)
                val _ = scheduler.onFaceRendered(localId, face, promotedTexture = null)
            }
            for (mip in 0 until targetMip) {
                val action = scheduler.step(localId, isDynamic = false, structuralVersion = 1L, moderateLoad = false, allowCapture = true, allowDynamicRecapture = true)
                assertTrue(action is LocalProbeCaptureScheduler.StepAction.PrefilterMip)
                assertFalse(scheduler.onPrefilterMipRendered(localId, mip, promotedTexture = null))
            }
        }

        // 1. Mid-prefilter probe switch cancels probe 10 at mip 3 and restarts capture at face 0 for probe 20.
        advanceToPrefilterMip(localId = 10L, targetMip = 3)
        assertEquals(LocalProbeCaptureScheduler.StagingPhase.PREFILTERING, scheduler.stagingPhase)
        assertEquals(3, scheduler.nextPrefilterMipLevel)

        val switchAction = scheduler.step(
            probeLocalId = 20L,
            isDynamic = false,
            structuralVersion = 1L,
            moderateLoad = false,
            allowCapture = true,
            allowDynamicRecapture = true,
        )
        assertTrue(switchAction is LocalProbeCaptureScheduler.StepAction.CaptureFace)
        val switchCap = switchAction as LocalProbeCaptureScheduler.StepAction.CaptureFace
        assertEquals(20L, switchCap.probeLocalId)
        assertEquals(0, switchCap.faceIndex)
        assertTrue(switchCap.isFirstFace)
        assertEquals(LocalProbeCaptureScheduler.StagingPhase.CAPTURING, scheduler.stagingPhase)
        assertNull(scheduler.readyTextureFor(10L))

        // 2. Mid-prefilter cancellation when leaving probe (probeLocalId == null) or allowCapture == false.
        val _ = scheduler.clearAll()
        advanceToPrefilterMip(localId = 30L, targetMip = 2)
        val leftProbe = scheduler.step(
            probeLocalId = null,
            isDynamic = false,
            structuralVersion = 1L,
            moderateLoad = false,
            allowCapture = true,
            allowDynamicRecapture = true,
        )
        assertTrue(leftProbe is LocalProbeCaptureScheduler.StepAction.Idle)
        assertNull((leftProbe as LocalProbeCaptureScheduler.StepAction.Idle).readyTexture)
        assertEquals(LocalProbeCaptureScheduler.StagingPhase.IDLE, scheduler.stagingPhase)
        assertNull(scheduler.stagingProbeLocalId)

        advanceToPrefilterMip(localId = 31L, targetMip = 4)
        val disabled = scheduler.step(
            probeLocalId = 31L,
            isDynamic = false,
            structuralVersion = 1L,
            moderateLoad = false,
            allowCapture = false,
            allowDynamicRecapture = true,
        )
        assertTrue(disabled is LocalProbeCaptureScheduler.StepAction.Idle)
        assertEquals(LocalProbeCaptureScheduler.StagingPhase.IDLE, scheduler.stagingPhase)
        assertNull(scheduler.stagingProbeLocalId)

        // 3. Mid-prefilter failure falls back cleanly to promoting hardware-mipped source cubemap.
        advanceToPrefilterMip(localId = 40L, targetMip = 2)
        assertTrue(scheduler.onPrefilterFallback(probeLocalId = 40L, fallbackTexture = "source_40"))
        assertEquals(LocalProbeCaptureScheduler.StagingPhase.IDLE, scheduler.stagingPhase)
        assertEquals("source_40", scheduler.readyTextureFor(40L))
    }

    @Test
    fun renderTierAndFilamentPolicyResolveLocalProbeResolutionAcrossTiersPresetsAndPowerStates() {
        // Tier ceilings.
        assertEquals(0, RenderTierPolicy.CONSTRAINED.maxLocalProbeCubemapSize)
        assertEquals(128, RenderTierPolicy.STANDARD.maxLocalProbeCubemapSize)
        assertEquals(256, RenderTierPolicy.HIGH_END.maxLocalProbeCubemapSize)

        val normalPower = FilamentPowerLoadPolicy()
        val thermalPower = FilamentPowerLoadPolicy(thermalThrottling = true)
        val batteryPower = FilamentPowerLoadPolicy(batterySaverEnabled = true)
        val conservePower = FilamentPowerLoadPolicy(conserveMode = true)

        // HIGH_END with High (4), High-Ultra (5), Ultra (6) -> 256x256, 9 mips, SH mip 7.
        for (preset in 4..6) {
            val spec = FilamentRenderPolicy.resolveLocalProbeResolution(
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = preset,
                powerPolicy = normalPower,
                moderateLoad = false,
            )
            assertEquals("HIGH_END preset $preset size", 256, spec.size)
            assertEquals("HIGH_END preset $preset mips", 9, spec.mipLevels)
            assertEquals("HIGH_END preset $preset SH readback mip", 7, spec.shReadbackMipLevel)
        }

        // HIGH_END with Medium (2) / Mid-High (3) -> 128x128, 8 mips, SH mip 6.
        for (preset in 2..3) {
            val spec = FilamentRenderPolicy.resolveLocalProbeResolution(
                deviceTier = DeviceTier.HIGH_END,
                presetLevel = preset,
                powerPolicy = normalPower,
                moderateLoad = false,
            )
            assertEquals(128, spec.size)
            assertEquals(8, spec.mipLevels)
            assertEquals(6, spec.shReadbackMipLevel)
        }

        // STANDARD with Medium (2) through Ultra (6) -> capped at 128x128, 8 mips, SH mip 6.
        for (preset in 2..6) {
            val spec = FilamentRenderPolicy.resolveLocalProbeResolution(
                deviceTier = DeviceTier.STANDARD,
                presetLevel = preset,
                powerPolicy = normalPower,
                moderateLoad = false,
            )
            assertEquals("STANDARD preset $preset size", 128, spec.size)
            assertEquals("STANDARD preset $preset mips", 8, spec.mipLevels)
            assertEquals("STANDARD preset $preset SH readback mip", 6, spec.shReadbackMipLevel)
        }

        // Low presets (0, 1), moderate load, CONSTRAINED tier, or constrained power states -> 64x64, 7 mips, SH mip 5.
        val lowCases = listOf(
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.HIGH_END, presetLevel = 0, powerPolicy = normalPower),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.HIGH_END, presetLevel = 1, powerPolicy = normalPower),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.STANDARD, presetLevel = 1, powerPolicy = normalPower),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.HIGH_END, presetLevel = 6, powerPolicy = normalPower, moderateLoad = true),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.STANDARD, presetLevel = 4, powerPolicy = normalPower, moderateLoad = true),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.CONSTRAINED, presetLevel = 6, powerPolicy = normalPower),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.HIGH_END, presetLevel = 6, powerPolicy = thermalPower),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.HIGH_END, presetLevel = 6, powerPolicy = batteryPower),
            FilamentRenderPolicy.resolveLocalProbeResolution(DeviceTier.HIGH_END, presetLevel = 6, powerPolicy = conservePower),
        )
        for (spec in lowCases) {
            assertEquals(64, spec.size)
            assertEquals(7, spec.mipLevels)
            assertEquals(5, spec.shReadbackMipLevel)
        }
    }

    @Test
    fun localProbeSchedulerStepsSevenEightNinePrefilterMipsAndRetiresOnResolutionChange() {
        val scheduler = LocalProbeCaptureScheduler<String>(maxCachedStaticProbes = 4, prefilterMipLevels = 7)

        fun captureAndPrefilter(localId: Long, expectedLevels: Int, token: String) {
            for (face in 0 until LocalProbeCaptureScheduler.FACE_COUNT) {
                val action = scheduler.step(
                    probeLocalId = localId,
                    isDynamic = false,
                    structuralVersion = 1L,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue("Expected CaptureFace $face", action is LocalProbeCaptureScheduler.StepAction.CaptureFace)
                val _ = scheduler.onFaceRendered(localId, face, promotedTexture = null)
            }
            for (mip in 0 until expectedLevels) {
                val action = scheduler.step(
                    probeLocalId = localId,
                    isDynamic = false,
                    structuralVersion = 1L,
                    moderateLoad = false,
                    allowCapture = true,
                    allowDynamicRecapture = true,
                )
                assertTrue("Expected PrefilterMip $mip of $expectedLevels", action is LocalProbeCaptureScheduler.StepAction.PrefilterMip)
                val pf = action as LocalProbeCaptureScheduler.StepAction.PrefilterMip
                assertEquals(mip, pf.mipLevel)
                assertEquals(mip == 0, pf.isFirstMip)
                assertEquals(mip == expectedLevels - 1, pf.isLastMip)
                val promoted = scheduler.onPrefilterMipRendered(
                    probeLocalId = localId,
                    mipLevel = mip,
                    promotedTexture = if (pf.isLastMip) token else null,
                )
                assertEquals(pf.isLastMip, promoted)
            }
        }

        // 1. 64px (7 mips)
        captureAndPrefilter(1L, expectedLevels = 7, token = "probe1_64")
        assertEquals("probe1_64", scheduler.readyTextureFor(1L))
        assertEquals(7, scheduler.prefilterMipLevels)

        // 2. Upgrade to 128px (8 mips) -> retires old 64px texture and clears cache.
        val retiredTo128 = scheduler.updatePrefilterMipLevels(8)
        assertEquals(listOf("probe1_64"), retiredTo128)
        assertEquals(0, scheduler.cachedCount)
        assertEquals(8, scheduler.prefilterMipLevels)

        // Same level again is a no-op.
        assertTrue(scheduler.updatePrefilterMipLevels(8).isEmpty())

        captureAndPrefilter(1L, expectedLevels = 8, token = "probe1_128")
        assertEquals("probe1_128", scheduler.readyTextureFor(1L))

        // 3. Upgrade to 256px (9 mips) -> retires old 128px texture and steps 9 mip levels.
        val retiredTo256 = scheduler.updatePrefilterMipLevels(9)
        assertEquals(listOf("probe1_128"), retiredTo256)
        assertEquals(9, scheduler.prefilterMipLevels)

        captureAndPrefilter(1L, expectedLevels = 9, token = "probe1_256")
        assertEquals("probe1_256", scheduler.readyTextureFor(1L))
    }
}
