package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.ClickAction
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectSound
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleParams
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.ReflectionProbeParams
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.SoundFlags
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.BackgroundFramePrepWorker
import app.linkpoint.viewer.world.shared.SceneCullingResult
import app.linkpoint.viewer.world.shared.SharedFramePacingCoordinator
import app.linkpoint.viewer.world.shared.SharedSceneCuller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.sqrt
import kotlin.math.tan

class AdaptiveScreenSizeCullingTest {
    private fun prim(
        localId: Long,
        pos: Vec3 = Vec3(128f, 178f, 25f),
        scale: Vec3 = Vec3(0.05f, 0.05f, 0.05f),
        parentId: Long = 0L,
        attachmentPoint: Int = 0,
        sculpt: SculptInfo? = null,
        isAnimesh: Boolean = false,
        light: LightParams? = null,
        reflectionProbe: ReflectionProbeParams? = null,
        particles: ParticleParams? = null,
        sound: ObjectSound? = null,
        text: String? = null,
        textColor: Int = SimObject.DEFAULT_TEXT_COLOR,
        clickAction: Int = ClickAction.TOUCH,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = parentId,
        attachmentPoint = attachmentPoint,
        pcode = PCode.PRIM,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = scale,
        params = PrimParams(),
        sculpt = sculpt,
        isAnimesh = isAnimesh,
        light = light,
        reflectionProbe = reflectionProbe,
        particles = particles,
        sound = sound,
        text = text,
        textColor = textColor,
        clickAction = clickAction,
    )

    private fun avatar(
        localId: Long,
        pos: Vec3,
    ): SimObject = SimObject(
        localId = localId,
        fullId = UUID(1L, localId),
        parentId = 0L,
        pcode = PCode.AVATAR,
        position = pos,
        rotation = Quat.IDENTITY,
        scale = Vec3(0.45f, 0.6f, 1.8f),
        params = PrimParams(),
    )

    private fun dummyParticles(): ParticleParams = ParticleParams(
        partFlags = 0L,
        pattern = 1,
        maxAge = 5f,
        startAge = 0f,
        innerAngle = 0f,
        outerAngle = 0f,
        burstRate = 0.1f,
        burstRadius = 0f,
        burstSpeedMin = 0.1f,
        burstSpeedMax = 0.2f,
        burstPartCount = 1,
        angularVelocity = Vec3.ZERO,
        partAcceleration = Vec3.ZERO,
        textureId = UUID(0L, 0L),
        targetId = UUID(0L, 0L),
        dataFlags = 0L,
        partMaxAge = 1f,
        startColor = floatArrayOf(1f, 1f, 1f, 1f),
        endColor = floatArrayOf(1f, 1f, 1f, 0f),
        startScaleX = 0.1f,
        startScaleY = 0.1f,
        endScaleX = 0.1f,
        endScaleY = 0.1f,
    )

    /** Construct a cubic scale vector whose unfloored bounding radius `0.5 * scale.length()` equals [radius]. */
    private fun scaleForRadius(radius: Float): Vec3 {
        val side = (2f * radius) / sqrt(3f)
        return Vec3(side, side, side)
    }

    /** Exact projected screen-space diameter in pixels for verification against squared-distance culling math. */
    private fun projectedDiameterPx(radius: Float, distance: Float, viewportHeightPx: Int, fovYDegrees: Float): Float {
        val focalPx = viewportHeightPx / (2f * tan(Math.toRadians(fovYDegrees.toDouble()) * 0.5).toFloat())
        return (2f * radius * focalPx) / distance
    }

    @Test
    fun `resolveScreenSizeCullMinPx scales across device tiers, thermal tiers, and battery saver`() {
        assertEquals(
            1.5f,
            WorldRenderOptimization.resolveScreenSizeCullMinPx(
                deviceTier = DeviceTier.HIGH_END,
                thermalTier = ThermalHeadroomTier.NORMAL,
                batterySaverEnabled = false,
            ),
            0.001f,
        )
        assertEquals(
            2.0f,
            WorldRenderOptimization.resolveScreenSizeCullMinPx(
                deviceTier = DeviceTier.STANDARD,
                thermalTier = ThermalHeadroomTier.NORMAL,
                batterySaverEnabled = false,
            ),
            0.001f,
        )
        assertEquals(
            3.0f,
            WorldRenderOptimization.resolveScreenSizeCullMinPx(
                deviceTier = DeviceTier.CONSTRAINED,
                thermalTier = ThermalHeadroomTier.NORMAL,
                batterySaverEnabled = false,
            ),
            0.001f,
        )
        for (tier in DeviceTier.entries) {
            assertEquals(
                3.0f,
                WorldRenderOptimization.resolveScreenSizeCullMinPx(
                    deviceTier = tier,
                    thermalTier = ThermalHeadroomTier.PRE_THROTTLE,
                    batterySaverEnabled = false,
                ),
                0.001f,
            )
            assertEquals(
                4.0f,
                WorldRenderOptimization.resolveScreenSizeCullMinPx(
                    deviceTier = tier,
                    thermalTier = ThermalHeadroomTier.THROTTLED,
                    batterySaverEnabled = false,
                ),
                0.001f,
            )
            assertEquals(
                4.0f,
                WorldRenderOptimization.resolveScreenSizeCullMinPx(
                    deviceTier = tier,
                    thermalTier = ThermalHeadroomTier.NORMAL,
                    batterySaverEnabled = true,
                ),
                0.001f,
            )
        }
    }

    @Test
    fun `OS Power Save Mode activates 4px screen-size culling via effectiveBatterySaver even when in-app toggle is off`() {
        val pacing = SharedFramePacingCoordinator(deviceTier = DeviceTier.STANDARD)
        val normalSync = pacing.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(powerState = DevicePowerState(osPowerSaveMode = false)),
            vsyncMode = VSyncMode.DEFAULT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
            forceSync = true,
        )
        assertFalse(pacing.effectiveBatterySaver)
        assertEquals(ThermalHeadroomTier.NORMAL, pacing.appliedThermalTier)
        assertEquals(DeviceTier.STANDARD, pacing.currentDeviceTier)
        assertTrue(normalSync.telemetryChanged || normalSync.vsyncDirty)

        val normalMinPx = WorldRenderOptimization.resolveScreenSizeCullMinPx(
            deviceTier = pacing.currentDeviceTier,
            thermalTier = pacing.appliedThermalTier,
            batterySaverEnabled = pacing.effectiveBatterySaver,
        )
        assertEquals(2.0f, normalMinPx, 0.001f)

        // Enable Android OS Power Save Mode while keeping the in-app Battery Saver toggle off.
        val powerSaveSync = pacing.syncDisplayTelemetry(
            telemetry = DisplayPowerTelemetry(powerState = DevicePowerState(osPowerSaveMode = true)),
            vsyncMode = VSyncMode.DEFAULT,
            frameRateCap = FrameRateCap.AUTO,
            batterySaverEnabled = false,
        )
        assertTrue(powerSaveSync.telemetryChanged)
        assertTrue(pacing.effectiveBatterySaver)

        val osPowerSaveMinPx = WorldRenderOptimization.resolveScreenSizeCullMinPx(
            deviceTier = pacing.currentDeviceTier,
            thermalTier = pacing.appliedThermalTier,
            batterySaverEnabled = pacing.effectiveBatterySaver,
        )
        assertEquals(4.0f, osPowerSaveMinPx, 0.001f)

        // Verify a 3.0 px distant prim stays visible under normal mode (2.0 px) and culls under OS Power Save Mode (4.0 px).
        val viewportHeight = 1080
        val fovY = 60f
        val distance = 50f
        val focalPx = viewportHeight / (2f * tan(Math.toRadians(fovY.toDouble()) * 0.5).toFloat())
        val radiusFor3Px = (3.0f * distance) / (2f * focalPx)
        val mediumSmallPrim = prim(
            localId = 500L,
            pos = Vec3(128f, 128f + distance, 25f),
            scale = scaleForRadius(radiusFor3Px),
        )
        val scene = SceneStore().apply { putForTest(mediumSmallPrim) }
        val filter = RenderDebugFilter()

        val normalResult = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = normalMinPx,
            viewportHeightPx = viewportHeight,
            fovYDegrees = fovY,
        )
        assertEquals(listOf(500L), normalResult.candidates.map { it.obj.localId })
        assertEquals(0, normalResult.culledCount)

        val powerSaveResult = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = osPowerSaveMinPx,
            viewportHeightPx = viewportHeight,
            fovYDegrees = fovY,
        )
        assertTrue(powerSaveResult.candidates.isEmpty())
        assertEquals(1, powerSaveResult.culledCount)
    }

    @Test
    fun `squared-distance projection math accurately culls below minPx and admits above hysteresis band`() {
        val viewportHeight = 1080
        val fovY = 60f
        val minPx = 2.0f
        val distance = 50f
        val focalPx = viewportHeight / (2f * tan(Math.toRadians(fovY.toDouble()) * 0.5).toFloat())

        // Exact radius that projects to `px` pixels at `distance`.
        fun radiusForPx(px: Float): Float = (px * distance) / (2f * focalPx)

        val belowMin = prim(localId = 100L, pos = Vec3(128f, 128f + distance, 25f), scale = scaleForRadius(radiusForPx(1.90f)))
        val borderline = prim(localId = 101L, pos = Vec3(128f, 128f + distance, 25f), scale = scaleForRadius(radiusForPx(2.15f)))
        val aboveReenter = prim(localId = 102L, pos = Vec3(128f, 128f + distance, 25f), scale = scaleForRadius(radiusForPx(2.40f)))

        // Sanity-check our test fixture radii against the reference formula.
        assertTrue(projectedDiameterPx(SharedSceneCuller.rawBoundingRadius(belowMin), distance, viewportHeight, fovY) < minPx)
        val borderPx = projectedDiameterPx(SharedSceneCuller.rawBoundingRadius(borderline), distance, viewportHeight, fovY)
        assertTrue(borderPx > minPx && borderPx < minPx * SharedSceneCuller.SIZE_CULL_HYSTERESIS_FACTOR)
        assertTrue(
            projectedDiameterPx(SharedSceneCuller.rawBoundingRadius(aboveReenter), distance, viewportHeight, fovY) >
                minPx * SharedSceneCuller.SIZE_CULL_HYSTERESIS_FACTOR,
        )

        val scene = SceneStore().apply {
            putForTest(belowMin)
            putForTest(borderline)
            putForTest(aboveReenter)
        }
        val filter = RenderDebugFilter()

        // First frame (no prior visibility): only aboveReenter enters; belowMin and borderline are culled.
        val indexedFirst = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = minPx,
            viewportHeightPx = viewportHeight,
            fovYDegrees = fovY,
            priorVisibleLocalIds = emptySet(),
        )
        val listFirst = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = minPx,
            viewportHeightPx = viewportHeight,
            fovYDegrees = fovY,
            priorVisibleLocalIds = emptySet(),
        )

        assertEquals(listOf(102L), indexedFirst.candidates.map { it.obj.localId })
        assertEquals(2, indexedFirst.culledCount)
        assertEquals(indexedFirst.candidates.map { it.obj.localId }, listFirst.candidates.map { it.obj.localId })
        assertEquals(indexedFirst.culledCount, listFirst.culledCount)

        // When borderline WAS previously visible, 15% hysteresis keeps it visible (only belowMin culls).
        val priorVisible = setOf(100L, 101L, 102L)
        val indexedSecond = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = minPx,
            viewportHeightPx = viewportHeight,
            fovYDegrees = fovY,
            priorVisibleLocalIds = priorVisible,
        )
        val listSecond = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = minPx,
            viewportHeightPx = viewportHeight,
            fovYDegrees = fovY,
            priorVisibleLocalIds = priorVisible,
        )

        assertEquals(setOf(101L, 102L), indexedSecond.candidates.map { it.obj.localId }.toSet())
        assertEquals(1, indexedSecond.culledCount)
        assertEquals(indexedSecond.candidates.map { it.obj.localId }.toSet(), listSecond.candidates.map { it.obj.localId }.toSet())
        assertEquals(indexedSecond.culledCount, listSecond.culledCount)
    }

    @Test
    fun `exemptions preserve avatars, self attachments, near objects, isolated, selected, and functional objects`() {
        val farPos = Vec3(128f, 198f, 25f) // 70 m away
        val nearPos = Vec3(128f, 134f, 25f) // 6 m away (within 8 m NEAR_GUARD_DIST_SQ)
        val tinyScale = Vec3(0.01f, 0.01f, 0.01f)

        val selfAv = avatar(localId = 1L, pos = farPos)
        val selfTinyAtt = prim(
            localId = 2L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = selfAv.localId,
            attachmentPoint = 5, // Chest
        )
        val selfHudAtt = prim(
            localId = 3L,
            pos = Vec3.ZERO,
            scale = Vec3(0.5f, 0.5f, 0.5f),
            parentId = selfAv.localId,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
        )
        val otherAv = avatar(localId = 4L, pos = farPos)
        val otherTinyPrimAtt = prim(
            localId = 5L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = otherAv.localId,
            attachmentPoint = 5,
        )

        val nearTiny = prim(localId = 10L, pos = nearPos, scale = tinyScale)
        val farTinyCulled = prim(localId = 11L, pos = farPos, scale = tinyScale)
        val farTinySelected = prim(localId = 12L, pos = farPos, scale = tinyScale)
        val farLight = prim(localId = 13L, pos = farPos, scale = tinyScale, light = LightParams.DEFAULT)
        val farProbe = prim(localId = 14L, pos = farPos, scale = tinyScale, reflectionProbe = ReflectionProbeParams(isMirror = true))
        val farParticles = prim(localId = 15L, pos = farPos, scale = tinyScale, particles = dummyParticles())
        val farSoundActive = prim(
            localId = 16L,
            pos = farPos,
            scale = tinyScale,
            sound = ObjectSound(UUID.randomUUID(), gain = 1f, flags = SoundFlags.LOOP, radius = 10f),
        )
        val farSoundStopped = prim(
            localId = 17L,
            pos = farPos,
            scale = tinyScale,
            sound = ObjectSound(UUID.randomUUID(), gain = 1f, flags = SoundFlags.STOP, radius = 10f),
        )
        val farHoverText = prim(localId = 18L, pos = farPos, scale = tinyScale, text = "Shop Sign")
        val farSitClick = prim(localId = 19L, pos = farPos, scale = tinyScale, clickAction = ClickAction.SIT)
        val farDisabledClick = prim(localId = 20L, pos = farPos, scale = tinyScale, clickAction = ClickAction.DISABLED)

        val scene = SceneStore().apply {
            listOf(
                selfAv,
                selfTinyAtt,
                selfHudAtt,
                otherAv,
                otherTinyPrimAtt,
                nearTiny,
                farTinyCulled,
                farTinySelected,
                farLight,
                farProbe,
                farParticles,
                farSoundActive,
                farSoundStopped,
                farHoverText,
                farSitClick,
                farDisabledClick,
            ).forEach { putForTest(it) }
        }

        val filter = RenderDebugFilter()
        val exemptIds = setOf(farTinySelected.localId)
        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 3.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
            exemptLocalIds = exemptIds,
        )
        val list = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = filter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 3.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
            exemptLocalIds = exemptIds,
        )

        val expectedVisible = setOf(
            selfAv.localId,
            selfTinyAtt.localId,
            otherAv.localId,
            nearTiny.localId,
            farTinySelected.localId,
            farLight.localId,
            farProbe.localId,
            farParticles.localId,
            farSoundActive.localId,
            farHoverText.localId,
            farSitClick.localId,
        )
        assertEquals(expectedVisible, indexed.candidates.map { it.obj.localId }.toSet())
        assertEquals(expectedVisible, list.candidates.map { it.obj.localId }.toSet())
        // 4 size-culled items: otherTinyPrimAtt, farTinyCulled, farSoundStopped, farDisabledClick.
        assertEquals(4, indexed.culledCount)
        assertEquals(indexed.culledCount, list.culledCount)

        // Isolated tiny object must always pass size culling in both overloads.
        val isolatedFilter = RenderDebugFilter(isolatedLocalId = farTinyCulled.localId)
        val indexedIso = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = isolatedFilter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 4.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
        )
        val listIso = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 128f,
            culler = null,
            filter = isolatedFilter,
            selfLocalId = selfAv.localId,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 4.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
        )
        assertEquals(listOf(farTinyCulled.localId), indexedIso.candidates.map { it.obj.localId })
        assertEquals(listOf(farTinyCulled.localId), listIso.candidates.map { it.obj.localId })
        assertEquals(0, indexedIso.culledCount)
        assertEquals(0, listIso.culledCount)
    }

    @Test
    fun `mesh and animesh attachments are exempt from scale-based size culling at 40m and 200m`() {
        val mediumDistPos = Vec3(128f, 168f, 25f) // 40 m away
        val veryFarPos = Vec3(128f, 328f, 25f) // 200 m away
        val tinyScale = Vec3(0.01f, 0.01f, 0.01f)

        val mediumAv = avatar(localId = 1L, pos = mediumDistPos)
        // Rigged mesh attachment with tiny normalized scale (0.01m) is exempt from scale-based culling.
        val mediumMeshAtt = prim(
            localId = 2L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumAv.localId,
            attachmentPoint = 5,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5), // SculptKind.MESH
        )
        // Non-mesh child prim attached to a mesh attachment root is also exempt.
        val mediumChildOfMeshAtt = prim(
            localId = 12L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumMeshAtt.localId,
        )
        // Animesh attachment (and its non-animesh child prim) at 40 m must remain visible.
        val mediumAnimeshAtt = prim(
            localId = 8L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumAv.localId,
            attachmentPoint = 6,
            isAnimesh = true,
        )
        val mediumAnimeshAttChild = prim(
            localId = 9L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumAnimeshAtt.localId,
        )
        // Tiny non-mesh prim attachment (jewelry/ring) at same 40 m distance should cull.
        val mediumTinyPrimAtt = prim(
            localId = 3L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumAv.localId,
            attachmentPoint = 10,
        )
        // Child prim of a larger non-mesh attachment root inherits root bounds so parts don't vanish unevenly.
        val mediumLargeRoot = prim(
            localId = 4L,
            pos = Vec3.ZERO,
            scale = Vec3(0.6f, 0.6f, 0.6f),
            parentId = mediumAv.localId,
            attachmentPoint = 2,
        )
        val mediumTinyChildOfLargeRoot = prim(
            localId = 5L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumLargeRoot.localId,
        )

        // Very distant avatar (200 m): rigged mesh and animesh attachments remain visible under 4.0 px,
        // while tiny non-mesh prim attachments still cull.
        val farAv = avatar(localId = 6L, pos = veryFarPos)
        val farMeshAtt = prim(
            localId = 7L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = farAv.localId,
            attachmentPoint = 5,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
        )
        val farAnimeshAtt = prim(
            localId = 10L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = farAv.localId,
            attachmentPoint = 6,
            isAnimesh = true,
        )
        val farAnimeshAttChild = prim(
            localId = 11L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = farAnimeshAtt.localId,
        )
        val farTinyPrimAtt = prim(
            localId = 13L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = farAv.localId,
            attachmentPoint = 10,
        )

        val scene = SceneStore().apply {
            listOf(
                mediumAv,
                mediumMeshAtt,
                mediumChildOfMeshAtt,
                mediumAnimeshAtt,
                mediumAnimeshAttChild,
                mediumTinyPrimAtt,
                mediumLargeRoot,
                mediumTinyChildOfLargeRoot,
                farAv,
                farMeshAtt,
                farAnimeshAtt,
                farAnimeshAttChild,
                farTinyPrimAtt,
            ).forEach { putForTest(it) }
        }

        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 256f,
            culler = null,
            filter = RenderDebugFilter(),
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 4.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
        )
        val list = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 256f,
            culler = null,
            filter = RenderDebugFilter(),
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 4.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
        )

        val visibleIds = indexed.candidates.map { it.obj.localId }.toSet()
        assertTrue("Tiny-scale mesh attachment at 40m must remain visible", mediumMeshAtt.localId in visibleIds)
        assertTrue("Child of mesh attachment at 40m must remain visible", mediumChildOfMeshAtt.localId in visibleIds)
        assertTrue("Tiny-scale animesh attachment at 40m must remain visible", mediumAnimeshAtt.localId in visibleIds)
        assertTrue("Child of animesh attachment at 40m must remain visible", mediumAnimeshAttChild.localId in visibleIds)
        assertTrue("Child prim of large attachment root must inherit root bounds", mediumTinyChildOfLargeRoot.localId in visibleIds)
        assertTrue("Tiny-scale mesh attachment at 200m under 4px must remain visible", farMeshAtt.localId in visibleIds)
        assertTrue("Tiny-scale animesh attachment at 200m under 4px must remain visible", farAnimeshAtt.localId in visibleIds)
        assertTrue("Child of animesh attachment at 200m under 4px must remain visible", farAnimeshAttChild.localId in visibleIds)
        assertFalse("Tiny non-mesh prim attachment at 40m must cull", mediumTinyPrimAtt.localId in visibleIds)
        assertFalse("Tiny non-mesh prim attachment at 200m must cull", farTinyPrimAtt.localId in visibleIds)
        assertEquals(2, indexed.culledCount)
        assertEquals(visibleIds, list.candidates.map { it.obj.localId }.toSet())
        assertEquals(indexed.culledCount, list.culledCount)
    }

    @Test
    fun `world animesh and animesh linkset children are exempt from scale-based size culling at 40m and 200m`() {
        val mediumDistPos = Vec3(128f, 168f, 25f) // 40 m away
        val veryFarPos = Vec3(128f, 328f, 25f) // 200 m away
        val tinyScale = Vec3(0.01f, 0.01f, 0.01f)

        val mediumStandaloneAnimesh = prim(
            localId = 101L,
            pos = mediumDistPos,
            scale = tinyScale,
            isAnimesh = true,
        )
        val mediumAnimeshLinkRoot = prim(
            localId = 102L,
            pos = mediumDistPos,
            scale = tinyScale,
            isAnimesh = true,
        )
        val mediumAnimeshLinkChild = prim(
            localId = 103L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = mediumAnimeshLinkRoot.localId,
            isAnimesh = false,
        )
        val mediumTinyPrim = prim(
            localId = 104L,
            pos = mediumDistPos,
            scale = tinyScale,
        )

        val farStandaloneAnimesh = prim(
            localId = 201L,
            pos = veryFarPos,
            scale = tinyScale,
            isAnimesh = true,
        )
        val farAnimeshLinkRoot = prim(
            localId = 202L,
            pos = veryFarPos,
            scale = tinyScale,
            isAnimesh = true,
        )
        val farAnimeshLinkChild = prim(
            localId = 203L,
            pos = Vec3.ZERO,
            scale = tinyScale,
            parentId = farAnimeshLinkRoot.localId,
            isAnimesh = false,
        )
        val farTinyPrim = prim(
            localId = 204L,
            pos = veryFarPos,
            scale = tinyScale,
        )

        val scene = SceneStore().apply {
            listOf(
                mediumStandaloneAnimesh,
                mediumAnimeshLinkRoot,
                mediumAnimeshLinkChild,
                mediumTinyPrim,
                farStandaloneAnimesh,
                farAnimeshLinkRoot,
                farAnimeshLinkChild,
                farTinyPrim,
            ).forEach { putForTest(it) }
        }

        val indexed = SharedSceneCuller.collectCandidates(
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 256f,
            culler = null,
            filter = RenderDebugFilter(),
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 4.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
        )
        val list = SharedSceneCuller.collectCandidates(
            all = scene.snapshot(),
            scene = scene,
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            drawDistanceMeters = 256f,
            culler = null,
            filter = RenderDebugFilter(),
            selfLocalId = null,
            isMouselook = false,
            waterHiddenLocalIds = emptySet(),
            isJellyDolled = { false },
            minScreenSizePx = 4.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
        )

        val expectedVisible = setOf(
            mediumStandaloneAnimesh.localId,
            mediumAnimeshLinkRoot.localId,
            mediumAnimeshLinkChild.localId,
            farStandaloneAnimesh.localId,
            farAnimeshLinkRoot.localId,
            farAnimeshLinkChild.localId,
        )
        val visibleIds = indexed.candidates.map { it.obj.localId }.toSet()
        assertEquals(expectedVisible, visibleIds)
        assertFalse("Tiny non-mesh world prim at 40m must cull", mediumTinyPrim.localId in visibleIds)
        assertFalse("Tiny non-mesh world prim at 200m must cull", farTinyPrim.localId in visibleIds)
        assertEquals(2, indexed.culledCount)
        assertEquals(visibleIds, list.candidates.map { it.obj.localId }.toSet())
        assertEquals(indexed.culledCount, list.culledCount)
    }

    @Test
    fun `PreparedScene cache invalidates on pixel threshold, viewport height, FOV, and exempt selection changes`() {
        val cam = Vec3(128f, 128f, 25f)
        val filter = RenderDebugFilter()
        val prepared = BackgroundFramePrepWorker.PreparedScene(
            sceneVersion = 10L,
            camPos = cam,
            drawDistanceMeters = 128f,
            isMouselook = false,
            filter = filter,
            selfLocalId = 1L,
            culling = SceneCullingResult(emptyList(), 0, 0, 0, emptySet()),
            minScreenSizePx = 2.0f,
            viewportHeightPx = 1080,
            fovYDegrees = 60f,
            exemptLocalIds = setOf(42L),
        )

        // Exact match and within-tolerance match.
        assertTrue(
            prepared.matches(
                sceneVersion = 10L,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = false,
                filter = filter,
                selfLocalId = 1L,
                minScreenSizePx = 2.02f,
                viewportHeightPx = 1088,
                fovYDegrees = 60.5f,
                exemptLocalIds = setOf(42L),
            ),
        )

        // Pixel threshold changed (e.g., thermal tier escalation 2.0 -> 3.0).
        assertFalse(
            prepared.matches(
                sceneVersion = 10L,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = false,
                filter = filter,
                selfLocalId = 1L,
                minScreenSizePx = 3.0f,
                viewportHeightPx = 1080,
                fovYDegrees = 60f,
                exemptLocalIds = setOf(42L),
            ),
        )

        // Viewport height changed (e.g., split-screen / rotation 1080 -> 720).
        assertFalse(
            prepared.matches(
                sceneVersion = 10L,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = false,
                filter = filter,
                selfLocalId = 1L,
                minScreenSizePx = 2.0f,
                viewportHeightPx = 720,
                fovYDegrees = 60f,
                exemptLocalIds = setOf(42L),
            ),
        )

        // FOV changed (e.g., camera zoom 60 -> 45).
        assertFalse(
            prepared.matches(
                sceneVersion = 10L,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = false,
                filter = filter,
                selfLocalId = 1L,
                minScreenSizePx = 2.0f,
                viewportHeightPx = 1080,
                fovYDegrees = 45f,
                exemptLocalIds = setOf(42L),
            ),
        )

        // Exempt selection changed.
        assertFalse(
            prepared.matches(
                sceneVersion = 10L,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = false,
                filter = filter,
                selfLocalId = 1L,
                minScreenSizePx = 2.0f,
                viewportHeightPx = 1080,
                fovYDegrees = 60f,
                exemptLocalIds = setOf(42L, 99L),
            ),
        )
    }

    @Test
    fun `BackgroundFramePrepWorker forwards size culling parameters and respects cache invalidation`() {
        val scene = SceneStore()
        val largeObj = prim(localId = 1L, pos = Vec3(128f, 178f, 25f), scale = Vec3(2f, 2f, 2f))
        val tinyObj = prim(localId = 2L, pos = Vec3(128f, 178f, 25f), scale = Vec3(0.02f, 0.02f, 0.02f))
        scene.putForTest(largeObj)
        scene.putForTest(tinyObj)

        val worker = BackgroundFramePrepWorker("test-size-cull-prep")
        try {
            val cam = Vec3(128f, 128f, 25f)
            val forward = Vec3(0f, 1f, 0f)
            val filter = RenderDebugFilter()
            val culler = FrustumCuller.fromCamera(
                CameraPose(cam, Vec3(128f, 178f, 25f), fovYDegrees = 60f),
                aspect = 1.5f,
                near = 0.1f,
                far = 128f,
            )

            worker.schedule(
                scene = scene,
                camPos = cam,
                drawDistanceMeters = 128f,
                culler = culler,
                filter = filter,
                selfLocalId = null,
                isMouselook = false,
                waterHiddenLocalIds = emptySet(),
                isJellyDolledSnapshot = emptySet(),
                camForward = forward,
                minScreenSizePx = 2.0f,
                viewportHeightPx = 1080,
                fovYDegrees = 60f,
                exemptLocalIds = emptySet(),
                priorVisibleLocalIds = emptySet(),
            )
            assertTrue(worker.awaitIdleForTest(3_000L))

            // Mismatched exempt selection must not consume stale prepared scene.
            assertNull(
                worker.consumeIfFresh(
                    sceneVersion = scene.structuralVersion,
                    camPos = cam,
                    drawDistanceMeters = 128f,
                    isMouselook = false,
                    filter = filter,
                    selfLocalId = null,
                    camForward = forward,
                    minScreenSizePx = 2.0f,
                    viewportHeightPx = 1080,
                    fovYDegrees = 60f,
                    exemptLocalIds = setOf(2L),
                ),
            )

            // Matching parameters consume the prepared result with tinyObj culled.
            val consumed = worker.consumeIfFresh(
                sceneVersion = scene.structuralVersion,
                camPos = cam,
                drawDistanceMeters = 128f,
                isMouselook = false,
                filter = filter,
                selfLocalId = null,
                camForward = forward,
                minScreenSizePx = 2.0f,
                viewportHeightPx = 1080,
                fovYDegrees = 60f,
                exemptLocalIds = emptySet(),
            )
            assertNotNull(consumed)
            assertEquals(listOf(1L), consumed!!.candidates.map { it.obj.localId })
            assertEquals(1, consumed.culledCount)
        } finally {
            worker.shutdown()
        }
    }
}
