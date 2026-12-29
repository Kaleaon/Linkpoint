package app.linkpoint.viewer

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AssetBlacklistStore
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.scene.GriefGuardAnomalyKind
import app.linkpoint.core.scene.GriefGuardConfig
import app.linkpoint.core.scene.GriefGuardCoordinator
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleParams
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.SharedParticleStepCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GriefPanicShieldTest {

    private fun floodParams(burstPartCount: Int = 200): ParticleParams = ParticleParams(
        partFlags = 0L,
        pattern = ParticleParams.PATTERN_DROP,
        maxAge = 0f,
        startAge = 0f,
        innerAngle = 0f,
        outerAngle = 0f,
        burstRate = 0.05f,
        burstRadius = 0f,
        burstSpeedMin = 0f,
        burstSpeedMax = 0f,
        burstPartCount = burstPartCount,
        angularVelocity = Vec3.ZERO,
        partAcceleration = Vec3.ZERO,
        textureId = UUID(0x1111L, 0x2222L),
        targetId = UUID(0L, 0L),
        dataFlags = 0x001L,
        partMaxAge = 5f,
        startColor = floatArrayOf(1f, 0f, 0f, 1f),
        endColor = floatArrayOf(0f, 0f, 1f, 0f),
        startScaleX = 0.5f,
        startScaleY = 0.5f,
        endScaleX = 0.5f,
        endScaleY = 0.5f,
    )

    @Test
    fun enableAndDisableSuppressesParticlesMutes3dAudioClampsNonSelfAvatarsAndRestoresPriorSettings() {
        var notifications = 0
        val controller = GriefPanicShieldController(onStateChanged = { notifications++ })
        val savedMaxParticles = 1024
        val savedMaxArc = 120_000

        // Inactive initially — saved settings pass through unchanged.
        assertFalse(controller.isActive)
        assertEquals(savedMaxParticles, controller.state.value.effectiveMaxParticles(savedMaxParticles))
        assertFalse(controller.state.value.effectiveMuteNonHud3dSounds)
        assertFalse(controller.state.value.effectiveForceJellyDollNonSelf)
        assertEquals(savedMaxArc, controller.state.value.effectiveMaxAvatarComplexity(savedMaxArc))

        // Enable Panic Shield in 1 toggle.
        assertTrue(controller.toggle())
        assertTrue(controller.isActive)
        assertEquals(1, notifications)
        assertEquals(0, controller.state.value.effectiveMaxParticles(savedMaxParticles))
        assertTrue(controller.state.value.effectiveMuteNonHud3dSounds)
        assertTrue(controller.state.value.effectiveForceJellyDollNonSelf)
        assertEquals(savedMaxArc, controller.state.value.effectiveMaxAvatarComplexity(savedMaxArc))

        // Verify non-self avatar is forced to JellyDoll while self avatar is never JellyDolled.
        val selfAvatar = SimObject(localId = 1L, fullId = UUID.randomUUID(), pcode = PCode.AVATAR)
        val nearbyAvatar = SimObject(localId = 2L, fullId = UUID.randomUUID(), pcode = PCode.AVATAR)
        val selfReport = AvatarComplexity.evaluate(
            avatar = selfAvatar,
            bodyAttachments = emptyList(),
            maxComplexity = savedMaxArc,
            isSelf = true,
            forceJellyDoll = controller.state.value.effectiveForceJellyDollNonSelf,
        )
        val nearbyReport = AvatarComplexity.evaluate(
            avatar = nearbyAvatar,
            bodyAttachments = emptyList(),
            maxComplexity = savedMaxArc,
            isSelf = false,
            override = AvatarRenderOverride.ALWAYS_RENDER,
            forceJellyDoll = controller.state.value.effectiveForceJellyDollNonSelf,
        )
        assertFalse(selfReport.isJellyDoll)
        assertTrue(nearbyReport.isJellyDoll)

        // Verify SharedParticleStepCoordinator drops particles to 0 on next frame when shield is active.
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 10L,
                fullId = UUID.randomUUID(),
                position = Vec3(0f, 5f, 0f),
                particles = floodParams(burstPartCount = 20),
            ),
        )
        val particleCoordinator = SharedParticleStepCoordinator()
        val normalStep = particleCoordinator.step(
            dt = 0.2f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 64f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = savedMaxParticles,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertTrue(normalStep.totalSprites > 0)

        val panicStep = particleCoordinator.step(
            dt = 0.2f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 64f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = controller.state.value.effectiveMaxParticles(savedMaxParticles),
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(0, panicStep.totalSprites)

        // Disable Panic Shield — all prior saved settings restore cleanly.
        assertFalse(controller.toggle())
        assertFalse(controller.isActive)
        assertEquals(2, notifications)
        assertEquals(savedMaxParticles, controller.state.value.effectiveMaxParticles(savedMaxParticles))
        assertFalse(controller.state.value.effectiveMuteNonHud3dSounds)
        assertFalse(controller.state.value.effectiveForceJellyDollNonSelf)

        val restoredAvatarReport = AvatarComplexity.evaluate(
            avatar = nearbyAvatar,
            bodyAttachments = emptyList(),
            maxComplexity = savedMaxArc,
            isSelf = false,
            override = AvatarRenderOverride.ALWAYS_RENDER,
            forceJellyDoll = controller.state.value.effectiveForceJellyDollNonSelf,
        )
        assertFalse(restoredAvatarReport.isJellyDoll)

        val restoredParticles = particleCoordinator.step(
            dt = 0.2f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 64f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = controller.state.value.effectiveMaxParticles(savedMaxParticles),
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertTrue(restoredParticles.totalSprites > 0)
    }

    @Test
    fun sharedParticleStepCoordinatorQuarantinesFloodEmitterViaGriefGuard() {
        var nowMs = 1_000L
        val store = AssetBlacklistStore()
        val griefGuard = GriefGuardCoordinator(
            blacklistStore = store,
            clock = { nowMs },
            config = GriefGuardConfig(
                particleSpriteCountThreshold = 150,
                particleSustainedDurationMs = 1_000L,
            ),
            regionNameProvider = { "Test Venue" },
        )
        val floodObjId = UUID.randomUUID()
        val floodOwnerId = UUID.randomUUID()
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 42L,
                fullId = floodObjId,
                ownerId = floodOwnerId,
                position = Vec3(0f, 5f, 0f),
                text = "Griefer Emitter",
                particles = floodParams(burstPartCount = 160),
            ),
        )
        val coordinator = SharedParticleStepCoordinator()

        // First step begins flood tracking (160 sprites >= 150 threshold, below instant-flood 320/80%).
        val first = coordinator.step(
            dt = 0.06f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 64f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 1_000,
            particleStepDivisor = 1,
            frustumCuller = null,
            assetBlacklist = store.state.value,
            griefGuard = griefGuard,
        )
        assertTrue(first.totalSprites >= 150)
        assertFalse(store.state.value.isTemporary(floodObjId))

        // Sustained 1.1s later -> auto-quarantined and sprites suppressed immediately.
        nowMs += 1_100L
        val quarantined = coordinator.step(
            dt = 0.06f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 64f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 1_000,
            particleStepDivisor = 1,
            frustumCuller = null,
            assetBlacklist = store.state.value,
            griefGuard = griefGuard,
        )
        assertEquals(0, quarantined.totalSprites)
        assertTrue(store.state.value.isTemporary(floodObjId))
        assertEquals(GriefGuardAnomalyKind.PARTICLE_FLOOD, griefGuard.state.value.incidents.single().reason)
    }
}
